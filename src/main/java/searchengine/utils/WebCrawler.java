package searchengine.utils;

import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import searchengine.model.Page;
import searchengine.model.Site;
import searchengine.model.Status;
import searchengine.repository.IndexRepository;
import searchengine.repository.LemmaRepository;
import searchengine.repository.PageRepository;
import searchengine.repository.SiteRepository;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;


import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class WebCrawler {
    private static final int SLEEP_TIME_MS = 1000;
    private static final String USER_AGENT = "HeliontSearchBot/1.0";
    private static final String REFERRER = "http://www.google.com";

    private final searchengine.model.Site site;
    private final PageRepository pageRepository;
    private final SiteRepository siteRepository;
    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final AtomicBoolean stopFlag = new AtomicBoolean(false);
    private final ForkJoinPool forkJoinPool;
    private final TransactionTemplate txTemplate;

    public WebCrawler(searchengine.model.Site site,
                      PageRepository pageRepository,
                      SiteRepository siteRepository,
                      LemmaRepository lemmaRepository,
                      IndexRepository indexRepository,
                      TransactionTemplate txTemplate) {
        this.site = site;
        this.pageRepository = pageRepository;
        this.siteRepository = siteRepository;
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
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

            // Проверяем доступность сайта
            Document rootDoc = fetchPageAndStatus(startUrl).getDoc();
            if (rootDoc == null) {
                throw new IOException("Сайт недоступен: " + startUrl);
            }

            PageCrawlerTask task = new PageCrawlerTask(startUrl, null);
            forkJoinPool.invoke(task);

            if (!stopFlag.get()) {
                // статус ставится в IndexingServiceImpl после успешного завершения
                log.info("Crawl finished for site {}", site.getUrl());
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

            // удаляем старую страницу (если есть)
            txTemplate.execute(s -> {
                Optional<Page> existingPage = pageRepository.findBySiteAndPath(site, path);
                existingPage.ifPresent(pageRepository::delete);
                return null;
            });

            FetchResult fetchResult = fetchPageAndStatus(url);
            if (fetchResult.getDoc() == null) {
                // сохраним запись с кодом ошибки (если нужно) или вернём false
                savePageSafely(path, null, fetchResult.getStatusCode());
                return false;
            }

            savePageSafely(path, fetchResult.getDoc(), fetchResult.getStatusCode());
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

                // Быстрая проверка в БД внутри транзакции для предотвращения гонок.
                Boolean already = txTemplate.execute(status -> pageRepository.findBySiteAndPath(site, path).isPresent());
                if (Boolean.TRUE.equals(already)) {
                    return;
                }

                Thread.sleep(SLEEP_TIME_MS);

                FetchResult result = fetchPageAndStatus(url);
                if (result.getDoc() == null) {
                    log.warn("Не удалось получить документ для {} код {}", url, result.getStatusCode());
                    // возможно сохранить запись с кодом ошибки
                    savePageSafely(path, null, result.getStatusCode());
                    return;
                }

                savePageSafely(path, result.getDoc(), result.getStatusCode());
                updateSiteStatusTime();

                if (!stopFlag.get()) {
                    List<String> links = extractLinks(result.getDoc(), url);

                    List<PageCrawlerTask> subTasks = new ArrayList<>();
                    for (String link : links) {
                        subTasks.add(new PageCrawlerTask(link, url));
                    }
                    invokeAll(subTasks);
                }
            } catch (Exception e) {
                log.error("Ошибка при обработке страницы {}: {}", url, e.getMessage(), e);
                // если ошибка на корневой странице — считаем это критической
                if (parentUrl == null) {
                    stopFlag.set(true);
                    throw new RuntimeException("Критическая ошибка при индексации: " + e.getMessage(), e);
                }
                // иначе продолжаем — мы уже логируем ошибку
            }
        }
    }

    /**
     * Возвращает объект с парой (Document, statusCode)
     */
    private FetchResult fetchPageAndStatus(String url) {
        try {
            Connection connection = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .referrer(REFERRER)
                    .timeout(10000)
                    .ignoreHttpErrors(true)
                    .followRedirects(true);

            Connection.Response response = connection.execute();
            int statusCode = response.statusCode();
            Document doc = null;

            // Если тело есть и статус < 400 — парсим
            if (response.hasHeader("Content-Type") && response.body() != null && statusCode < 400) {
                doc = response.parse();
            } else if (statusCode < 400) {
                // Попробуем парсить всё равно
                doc = response.parse();
            } else {
                log.warn("Получен HTTP-код {} для URL {}", statusCode, url);
            }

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
                    !link.matches("(?i).*(\\.(jpg|jpeg|png|gif|pdf|zip|rar|svg))$");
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
                log.info("Сохранена страница: {}{}", site.getUrl(), path);
            } catch (DataIntegrityViolationException ex) {
                // Дубликат (UNIQUE constraint) — игнорируем
                log.debug("Дубликат страницы (игнорируется): {}{}", site.getUrl(), path);
            } catch (Exception ex) {
                log.error("Ошибка при сохранении страницы {}{}: {}", site.getUrl(), path, ex.getMessage(), ex);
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

        public Document getDoc() { return doc; }
        public int getStatusCode() { return statusCode; }
    }
}
