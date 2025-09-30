package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import searchengine.config.CrawlerConfig;
import searchengine.config.Site;
import searchengine.config.SitesList;
import searchengine.model.Page;
import searchengine.model.Status;
import searchengine.repository.IndexRepository;
import searchengine.repository.LemmaRepository;
import searchengine.repository.PageRepository;
import searchengine.repository.SiteRepository;
import searchengine.utils.WebCrawler;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@Slf4j
public class IndexingServiceImpl implements IndexingService {

    private final SiteRepository siteRepository;
    private final PageRepository pageRepository;
    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final SitesList sitesList;
    private final LemmaFinder lemmaFinder;
    private final CrawlerConfig crawlerConfig;
    private final PlatformTransactionManager transactionManager;

    private final AtomicBoolean indexingInProgress = new AtomicBoolean(false);
    private ExecutorService executorService;
    private final ConcurrentHashMap<String, WebCrawler> webCrawlers = new ConcurrentHashMap<>();

    @Autowired
    public IndexingServiceImpl(SiteRepository siteRepository,
                               PageRepository pageRepository,
                               LemmaRepository lemmaRepository,
                               IndexRepository indexRepository,
                               SitesList sitesList,
                               LemmaFinder lemmaFinder,
                               CrawlerConfig crawlerConfig,
                               PlatformTransactionManager transactionManager) {
        this.siteRepository = siteRepository;
        this.pageRepository = pageRepository;
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.sitesList = sitesList;
        this.lemmaFinder = lemmaFinder;
        this.crawlerConfig = crawlerConfig;
        this.transactionManager = transactionManager;
    }

    @Override
    public boolean isIndexingInProgress() {
        if (indexingInProgress.get()) {
            return true;
        }
        return siteRepository.existsByStatus(Status.INDEXING);
    }

    public void startIndexing() throws Exception {
        if (!indexingInProgress.compareAndSet(false, true)) {
            throw new Exception("Индексация уже запущена");
        }

        try {
            log.info("Начало индексации");

            List<Site> sites = sitesList.getSites();
            if (sites == null || sites.isEmpty()) {
                indexingInProgress.set(false);
                return;
            }

            executorService = Executors.newFixedThreadPool(sites.size());

            CountDownLatch latch = new CountDownLatch(sites.size());

            for (Site configSite : sites) {
                transactionRemoveAndCreateSite(configSite);
                Optional<searchengine.model.Site> dbSiteOpt = siteRepository.findByUrl(configSite.getUrl());
                if (dbSiteOpt.isEmpty()) {
                    latch.countDown();
                    continue;
                }
                searchengine.model.Site savedSite = dbSiteOpt.get();

                TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
                WebCrawler webCrawler = new WebCrawler(
                        savedSite,
                        pageRepository,
                        siteRepository,
                        lemmaRepository,
                        indexRepository,
                        lemmaFinder,
                        crawlerConfig,
                        txTemplate
                );
                webCrawlers.put(savedSite.getUrl(), webCrawler);

                executorService.submit(() -> {
                    try {
                        webCrawler.crawl();
                        if (savedSite.getStatus() != Status.FAILED) {
                            savedSite.setStatus(Status.INDEXED);
                            savedSite.setStatusTime(LocalDateTime.now());
                            siteRepository.save(savedSite);
                            log.info("Сайт {} успешно проиндексирован", savedSite.getUrl());
                        }
                    } catch (Exception e) {
                        log.error("Ошибка при индексации сайта {}: {}", savedSite.getUrl(), e.getMessage(), e);
                        savedSite.setLastError(e.getMessage());
                        savedSite.setStatus(Status.FAILED);
                        savedSite.setStatusTime(LocalDateTime.now());
                        siteRepository.save(savedSite);
                    } finally {
                        webCrawlers.remove(savedSite.getUrl());
                        latch.countDown();
                    }
                });
            }

            executorService.shutdown();
            boolean finished = latch.await(30, TimeUnit.MINUTES);
            if (!finished) {
                log.warn("Не все задачи индексации завершились в отведённое время");
            }
        } catch (Exception e) {
            log.error("Ошибка при запуске индексации: {}", e.getMessage(), e);
            stopAllCrawlers();
            throw e;
        } finally {
            indexingInProgress.set(false);
        }
    }

    private void transactionRemoveAndCreateSite(Site configSite) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.execute(status -> {
            Optional<searchengine.model.Site> dbSiteOptional = siteRepository.findByUrl(configSite.getUrl());
            if (dbSiteOptional.isPresent()) {
                searchengine.model.Site existing = dbSiteOptional.get();
                pageRepository.deleteBySite(existing);
                siteRepository.delete(existing);
            }
            searchengine.model.Site site = new searchengine.model.Site();
            site.setUrl(configSite.getUrl());
            site.setName(configSite.getName());
            site.setStatus(Status.INDEXING);
            site.setStatusTime(LocalDateTime.now());
            siteRepository.save(site);
            return null;
        });
    }

    @Override
    public boolean stopIndexing() {
        if (!isIndexingInProgress()) {
            return false;
        }

        log.info("Остановка индексации");
        stopAllCrawlers();

        List<searchengine.model.Site> indexingSites = siteRepository.findByStatus(Status.INDEXING);
        for (searchengine.model.Site site : indexingSites) {
            site.setStatus(Status.FAILED);
            site.setLastError("Индексация остановлена пользователем");
            site.setStatusTime(LocalDateTime.now());
            siteRepository.save(site);
        }
        indexingInProgress.set(false);
        return true;
    }

    @Override
    public boolean indexPage(String url) throws Exception {
        if (url == null || url.isEmpty()) {
            throw new Exception("URL страницы не указан");
        }

        String siteUrl = extractSiteUrl(url);
        String pagePath = extractPagePath(url);

        Optional<Site> configSiteOptional = sitesList.getSites().stream()
                .filter(site -> siteUrl.startsWith(site.getUrl()))
                .findFirst();

        if (configSiteOptional.isEmpty()) {
            throw new Exception("Данная страница находится за пределами сайтов, указанных в конфигурационном файле");
        }

        Site configSite = configSiteOptional.get();
        Optional<searchengine.model.Site> dbSiteOptional = siteRepository.findByUrl(configSite.getUrl());

        searchengine.model.Site site;
        boolean isNewSite = false;

        if (dbSiteOptional.isPresent()) {
            site = dbSiteOptional.get();
        } else {
            site = new searchengine.model.Site();
            site.setUrl(configSite.getUrl());
            site.setName(configSite.getName());
            site.setStatus(Status.INDEXING);
            site.setStatusTime(LocalDateTime.now());
            site = siteRepository.save(site);
            isNewSite = true;
        }

        try {
            TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
            WebCrawler singlePageCrawler = new WebCrawler(
                    site,
                    pageRepository,
                    siteRepository,
                    lemmaRepository,
                    indexRepository,
                    lemmaFinder,
                    crawlerConfig,
                    txTemplate
            );

            boolean success = singlePageCrawler.crawlSinglePage(url);

            if (!success && isNewSite) {
                siteRepository.delete(site);
            }
            return success;
        } catch (Exception e) {
            log.error("Ошибка при индексации страницы {}: {}", url, e.getMessage(), e);

            if (isNewSite) {
                siteRepository.delete(site);
            }
            throw new Exception("Ошибка при индексации страницы: " + e.getMessage());
        }
    }

    private void stopAllCrawlers() {
        log.info("Остановка всех краулеров");

        if (executorService != null) {
            executorService.shutdownNow();
        }

        for (WebCrawler crawler : webCrawlers.values()) {
            crawler.stop();
        }

        webCrawlers.clear();
        indexingInProgress.set(false);
    }

    private String extractSiteUrl(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        try {
            java.net.URL parsedUrl = new java.net.URL(url);
            return parsedUrl.getProtocol() + "://" + parsedUrl.getHost();
        } catch (Exception e) {
            return "";
        }
    }

    private String extractPagePath(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        try {
            java.net.URL parsedUrl = new java.net.URL(url);
            String path = parsedUrl.getPath();
            return path.isEmpty() ? "/" : path;
        } catch (Exception e) {
            return "";
        }
    }
}






