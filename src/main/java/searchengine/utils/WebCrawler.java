package searchengine.utils;

import lombok.extern.slf4j.Slf4j;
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
    private static final int SLEEP_TIME_MS = 150;
    private final Site site;
    private final PageRepository pageRepository;
    private final SiteRepository siteRepository;
    private final LemmaRepository lemmaRepository;
    private  final IndexRepository indexRepository;

    private  final AtomicBoolean stopFlag = new AtomicBoolean(false);
    private final ForkJoinPool forkJoinPool;

    public WebCrawler(
            Site site,
            PageRepository pageRepository,
            SiteRepository siteRepository,
            LemmaRepository lemmaRepository,
            IndexRepository indexRepository) {
        this.site = site;
        this.pageRepository = pageRepository;
        this.siteRepository = siteRepository;
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.forkJoinPool = new ForkJoinPool();
    }

    public void stop(){
        stopFlag.set(true);
        forkJoinPool.shutdownNow();
    }

    public void crawl(){
        log.info("Начало обхода сайта: {}", site.getUrl());

        try{
            String startUrl = site.getUrl();

            // Проверяем доступность сайта перед запуском ForkJoinPool
            Document rootDoc = fetchPage(startUrl);
            if (rootDoc == null) {
                throw new IOException("Сайт недоступен: " + startUrl);
            }

            PageCrawlerTask task = new PageCrawlerTask(startUrl, null);
            forkJoinPool.invoke(task);

            if (!stopFlag.get()){
                site.setStatus(Status.INDEXED);
            }else{
                site.setStatus((Status.FAILED));
                site.setLastError("Индексация остановлена пользователем");
            }

        }catch (Exception e){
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

            Optional<Page> existingPage = pageRepository.findBySiteAndPath(site, path);
            if (existingPage.isPresent()) {
                pageRepository.delete(existingPage.get());
            }

            Document doc = fetchPage(url);
            if (doc == null) {
                return false;
            }

            savePage(path, doc, 200);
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

                Optional<Page> existingPage = pageRepository.findBySiteAndPath(site, path);
                if (existingPage.isPresent()) {
                    return;
                }

                Thread.sleep(SLEEP_TIME_MS);

                Document doc = fetchPage(url);
                if (doc == null) {
                    throw new IOException("Не удалось загрузить страницу: " + url); // Выбрасываем исключение
                }


                savePage(path, doc, 200);


                updateSiteStatusTime();


                if (!stopFlag.get()) {

                    List<String> links = extractLinks(doc, url);

                    List<PageCrawlerTask> subTasks = new ArrayList<>();
                    for (String link : links) {
                        subTasks.add(new PageCrawlerTask(link, url));
                    }

                    invokeAll(subTasks);
                }
            } catch (Exception e) {
                log.error("Ошибка при обработке страницы {}: {}", url, e.getMessage(), e);

                if (parentUrl == null) { // Если это корневая страница сайта
                    throw new RuntimeException("Ошибка при индексации сайта: " + e.getMessage(), e);
                }
            }
        }
    }

    private Document fetchPage(String url) throws IOException {
        try {
            return Jsoup.connect(url)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36")
                    .timeout(10000)
                    .get();
        } catch (IOException e) {
            log.error("Ошибка при загрузке страницы {}: {}", url, e.getMessage());
            throw e; // Перебрасываем исключение
        }
    }

    private List<String> extractLinks(Document doc, String baseUrl) {
        List<String> links = new ArrayList<>();
        Elements elements = doc.select("a[href]");

        for (Element element : elements) {
            String link = element.attr("abs:href");
            try {
                if (isValidInternalLink(link, baseUrl)) {
                    links.add(link);
                }
            } catch (Exception e) {
                log.error("Ошибка при обработке ссылки {}: {}", link, e.getMessage());
            }
        }

        return links;
    }

    private boolean isValidInternalLink(String link, String baseUrl) {
        if (link == null || link.isEmpty()) {
            return false;
        }

        try {

            URI uri = new URI(link);
            URI baseUri = new URI(baseUrl);

            return uri.getHost() != null &&
                    uri.getHost().equals(baseUri.getHost()) &&
                    !link.contains("#") && // Исключаем якори
                    !link.matches(".*\\.(jpg|jpeg|png|gif|pdf|zip|rar)$"); // Исключаем файлы
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private String extractPath(String url) {
        try {
            URI uri = new URI(url);
            String path = uri.getPath();
            return path.isEmpty() ? "/" : path;
        } catch (URISyntaxException e) {
            return "/";
        }
    }

    private void savePage(String path, Document doc, int statusCode) {
        Page page = new Page();
        page.setSite(site);
        page.setPath(path);
        page.setCode(statusCode);
        page.setContent(doc.html());
        pageRepository.save(page);

        log.info("Сохранена страница: {}{}", site.getUrl(), path);
    }

    private void updateSiteStatusTime() {
        site.setStatusTime(LocalDateTime.now());
        siteRepository.save(site);
    }
}







