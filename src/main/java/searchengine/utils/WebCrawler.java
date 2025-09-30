

package searchengine.utils;

import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import searchengine.config.CrawlerConfig;
import searchengine.model.*;
import searchengine.repository.*;
import searchengine.services.LemmaFinder;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class WebCrawler {

    private final Site site;
    private final PageRepository pageRepository;
    private final SiteRepository siteRepository;
    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final LemmaFinder lemmaFinder;
    private final CrawlerConfig crawlerConfig;
    private final AtomicBoolean stopFlag = new AtomicBoolean(false);
    private final ForkJoinPool forkJoinPool;
    private final TransactionTemplate txTemplate;

    public WebCrawler(Site site,
                      PageRepository pageRepository,
                      SiteRepository siteRepository,
                      LemmaRepository lemmaRepository,
                      IndexRepository indexRepository,
                      LemmaFinder lemmaFinder,
                      CrawlerConfig crawlerConfig,
                      TransactionTemplate txTemplate) {
        this.site = site;
        this.pageRepository = pageRepository;
        this.siteRepository = siteRepository;
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.lemmaFinder = lemmaFinder;
        this.crawlerConfig = crawlerConfig;
        this.forkJoinPool = new ForkJoinPool();
        this.txTemplate = txTemplate;
    }

    public void stop() {
        stopFlag.set(true);
        forkJoinPool.shutdownNow();
    }

    public void crawl() {
        log.info("Начало обхода сайта: {}", site.getUrl());
        try {
            String startUrl = site.getUrl();


            FetchResult rootFetch = fetchPageAndStatus(startUrl);
            if (rootFetch.getDoc() == null) {
                throw new IOException("Сайт недоступен: " + startUrl);
            }

            PageCrawlerTask task = new PageCrawlerTask(startUrl, null);
            forkJoinPool.invoke(task);

            if (!stopFlag.get()) {
                log.info("Crawl finished for site {}", site.getUrl());
                site.setStatus(Status.INDEXED);
            } else {
                site.setStatus(Status.FAILED);
                site.setLastError("Индексация остановлена пользователем");
            }
        } catch (Exception e) {
            log.error("Ошибка при обходе сайта {}: {}", site.getUrl(), e.getMessage(), e);
            site.setStatus(Status.FAILED);
            site.setLastError("Ошибка индексации: " + e.getMessage());
        } finally {
            site.setStatusTime(LocalDateTime.now());
            siteRepository.save(site);
            forkJoinPool.shutdownNow();
        }
    }

    public boolean crawlSinglePage(String url) {
        try {
            String path = extractPath(url);


            txTemplate.execute(s -> {
                pageRepository.findBySiteAndPath(site, path).ifPresent(page -> {
                    indexRepository.deleteAll(indexRepository.findByPage(page));
                    pageRepository.delete(page);
                });
                return null;
            });

            FetchResult fetchResult = fetchPageAndStatus(url);
            if (fetchResult.getDoc() == null || fetchResult.getStatusCode() >= 400) {
                savePageSafely(path, null, fetchResult.getStatusCode());
                return false;
            }

            savePageAndIndex(path, fetchResult.getDoc(), fetchResult.getStatusCode());
            return true;
        } catch (Exception e) {
            log.error("Ошибка при индексации страницы {}: {}", url, e.getMessage(), e);
            return false;
        }
    }

    private class PageCrawlerTask extends RecursiveAction {
        private final String url;
        private final String parentUrl;

        public PageCrawlerTask(String url, String parentUrl) {
            this.url = url;
            this.parentUrl = parentUrl;
        }

        @Override
        protected void compute() {
            if (stopFlag.get()) {
                return;
            }

            try {
                String path = extractPath(url);


                Boolean already = txTemplate.execute(status ->
                        pageRepository.findBySiteAndPath(site, path).isPresent());
                if (Boolean.TRUE.equals(already)) {
                    return;
                }

                Thread.sleep(crawlerConfig.getDelayMs());

                FetchResult result = fetchPageAndStatus(url);
                if (result.getDoc() == null) {
                    log.warn("Не удалось получить документ для {} код {}", url, result.getStatusCode());
                    savePageSafely(path, null, result.getStatusCode());
                    return;
                }


                if (result.getStatusCode() < 400) {
                    savePageAndIndex(path, result.getDoc(), result.getStatusCode());
                } else {
                    savePageSafely(path, result.getDoc(), result.getStatusCode());
                }

                updateSiteStatusTime();

                if (!stopFlag.get()) {
                    List<String> links = extractLinks(result.getDoc(), url);
                    List<PageCrawlerTask> subTasks = new ArrayList<>();
                    for (String link : links) {
                        subTasks.add(new PageCrawlerTask(link, url));
                    }
                    invokeAll(subTasks);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.info("Поток прерван для URL: {}", url);
            } catch (Exception e) {
                log.error("Ошибка при обработке страницы {}: {}", url, e.getMessage(), e);
                if (parentUrl == null) {
                    stopFlag.set(true);
                    throw new RuntimeException("Критическая ошибка при индексации: " + e.getMessage(), e);
                }
            }
        }
    }

    private FetchResult fetchPageAndStatus(String url) {
        try {
            Connection.Response response = Jsoup.connect(url)
                    .userAgent(crawlerConfig.getUserAgent())
                    .referrer(crawlerConfig.getReferrer())
                    .timeout(10000)
                    .ignoreHttpErrors(true)
                    .followRedirects(true)
                    .execute();

            int statusCode = response.statusCode();
            String contentType = response.contentType();

            if (statusCode >= 400 || contentType == null || !contentType.contains("text/html")) {
                log.info("Пропуск {} (код: {}, content-type: {})", url, statusCode, contentType);
                return new FetchResult(null, statusCode);
            }

            Document doc = response.parse();
            return new FetchResult(doc, statusCode);
        } catch (IOException e) {
            log.error("Ошибка при загрузке страницы {}: {}", url, e.getMessage());
            return new FetchResult(null, 0);
        }
    }

    private List<String> extractLinks(Document doc, String baseUrl) {
        List<String> links = new ArrayList<>();
        Elements elements = doc.select("a[href]");
        for (Element element : elements) {
            String link = element.attr("abs:href");
            try {
                if (isValidInternalLink(link, site.getUrl())) {
                    links.add(link);
                }
            } catch (Exception e) {
                log.error("Ошибка при обработке ссылки {}: {}", link, e.getMessage());
            }
        }
        return links;
    }

    private boolean isValidInternalLink(String link, String baseSiteUrl) {
        if (link == null || link.isEmpty()) {
            return false;
        }

        try {
            URI uri = new URI(link);
            URI baseUri = new URI(baseSiteUrl);
            String host = uri.getHost();
            return host != null &&
                    host.equals(baseUri.getHost()) &&
                    !link.contains("#") &&
                    !link.matches("(?i).*\\.(jpg|jpeg|png|gif|pdf|zip|rar|svg|webp|mp4|avi|doc|docx)$");
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private String extractPath(String url) {
        try {
            URI uri = new URI(url);
            String path = uri.getPath();
            return (path == null || path.isEmpty()) ? "/" : path;
        } catch (URISyntaxException e) {
            return "/";
        }
    }

    private void savePageSafely(String path, Document doc, int statusCode) {
        txTemplate.execute(status -> {
            try {
                Page page = new Page();
                page.setSite(site);
                page.setPath(path);
                page.setCode(statusCode);
                page.setContent(doc == null ? "" : doc.html());
                pageRepository.save(page);
                log.info("Сохранена страница (без индексации): {}{}", site.getUrl(), path);
            } catch (DataIntegrityViolationException ex) {
                log.debug("Дубликат страницы (игнорируется): {}{}", site.getUrl(), path);
            } catch (Exception ex) {
                log.error("Ошибка при сохранении страницы {}{}: {}", site.getUrl(), path, ex.getMessage(), ex);
                throw ex;
            }
            return null;
        });
    }

    private void savePageAndIndex(String path, Document doc, int statusCode) {
        txTemplate.execute(status -> {
            try {
                // Сохраняем страницу
                Page page = new Page();
                page.setSite(site);
                page.setPath(path);
                page.setCode(statusCode);
                page.setContent(doc.html());
                page = pageRepository.save(page);
                log.info("Сохранена страница: {}{}", site.getUrl(), path);

                // Извлекаем и индексируем леммы
                String text = lemmaFinder.cleanHtml(doc.html());
                Map<String, Integer> lemmas = lemmaFinder.collectLemmas(text);

                for (Map.Entry<String, Integer> entry : lemmas.entrySet()) {
                    String lemmaText = entry.getKey();
                    Integer count = entry.getValue();

                    Lemma lemma = lemmaRepository.findBySiteAndLemma(site, lemmaText)
                            .orElseGet(() -> {
                                Lemma newLemma = new Lemma();
                                newLemma.setSite(site);
                                newLemma.setLemma(lemmaText);
                                newLemma.setFrequency(0);
                                return newLemma;
                            });

                    lemma.setFrequency(lemma.getFrequency() + 1);
                    lemma = lemmaRepository.save(lemma);

                    Index index = new Index();
                    index.setPage(page);
                    index.setLemma(lemma);
                    index.setRank(count.floatValue());
                    indexRepository.save(index);
                }

                log.info("Проиндексировано {} лемм для страницы {}{}", lemmas.size(), site.getUrl(), path);

            } catch (DataIntegrityViolationException ex) {
                log.debug("Дубликат страницы (игнорируется): {}{}", site.getUrl(), path);
            } catch (Exception ex) {
                log.error("Ошибка при сохранении и индексации страницы {}{}: {}", site.getUrl(), path, ex.getMessage(), ex);
                throw ex;
            }
            return null;
        });
    }

    private void updateSiteStatusTime() {
        txTemplate.execute(status -> {
            site.setStatusTime(LocalDateTime.now());
            siteRepository.save(site);
            return null;
        });
    }

    private static class FetchResult {
        private final Document doc;
        private final int statusCode;

        public FetchResult(Document doc, int statusCode) {
            this.doc = doc;
            this.statusCode = statusCode;
        }

        public Document getDoc() {
            return doc;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }
}
