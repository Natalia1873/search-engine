package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@Slf4j
@Transactional
public class IndexingServiceImpl implements IndexingService {

    private final SiteRepository siteRepository;
    private final PageRepository pageRepository;
    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final SitesList sitesList;

    private final AtomicBoolean indexingInProgress = new AtomicBoolean(false);
    private ExecutorService executorService;
    private final ConcurrentHashMap<String, WebCrawler> webCrawlers = new ConcurrentHashMap<>();

    @Autowired
    public IndexingServiceImpl(SiteRepository siteRepository, PageRepository pageRepository, LemmaRepository lemmaRepository, IndexRepository indexRepository, SitesList sitesList) {
        this.siteRepository = siteRepository;
        this.pageRepository = pageRepository;
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.sitesList = sitesList;
    }

    @Override
    public boolean isIndexingInProgress() {
        if (indexingInProgress.get()) {
            return true;
        }
        return siteRepository.findByStatus(Status.INDEXING).size() > 0;
    }

    public void startIndexing() throws Exception {
        if (isIndexingInProgress()) {
            throw new Exception("Индексация уже запущена");
        }
        if (!indexingInProgress.compareAndSet(false, true)) {
            throw new Exception("Индексация уже запущена");
        }

        try {
            log.info("Начало индексации");

            List<Site> sites = sitesList.getSites();

            executorService = Executors.newFixedThreadPool(sites.size());

            for (Site configSite : sites) {
                Optional<searchengine.model.Site> dbSiteOptional = siteRepository.findByUrl(configSite.getUrl());

                searchengine.model.Site site;

                if (dbSiteOptional.isPresent()) {
                    site = dbSiteOptional.get();
                    siteRepository.delete(site);

                    site = new searchengine.model.Site();
                    site.setUrl(configSite.getUrl());
                    site.setName(configSite.getName());
                } else {
                    site = new searchengine.model.Site();
                    site.setUrl(configSite.getUrl());
                    site.setName(configSite.getName());
                }

                site.setStatus(Status.INDEXING);
                site.setStatusTime(LocalDateTime.now());

                final searchengine.model.Site savedSite = siteRepository.save(site);

                WebCrawler webCrawler = new WebCrawler(savedSite, pageRepository, siteRepository, lemmaRepository, indexRepository);

                webCrawlers.put(savedSite.getUrl(), webCrawler);

                executorService.submit(() -> {
                    try {
                        webCrawler.crawl();

                        savedSite.setStatus(Status.INDEXED);
                        savedSite.setStatusTime(LocalDateTime.now());
                        siteRepository.save(savedSite);

                        log.info("Сайт {} успешно проиндексирован", savedSite.getUrl());
                    } catch (Exception e) {
                        log.error("Ошибка при индексации сайта {}: {}", savedSite.getUrl(), e.getMessage(), e);
                        savedSite.setLastError(e.getMessage());
                        savedSite.setStatus(Status.FAILED);
                        savedSite.setStatusTime(LocalDateTime.now());
                        siteRepository.save(savedSite);
                    } finally {
                        webCrawlers.remove(savedSite.getUrl());

                    }
                });
            }

        } catch (Exception e) {
            log.error("Ошибка при запуске индексации: {}", e.getMessage(), e);
            stopAllCrawlers();
            throw e;
        }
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
        return true;
    }

    @Override
    public boolean indexPage(String url) throws Exception {
        if (url == null || url.isEmpty()){
            throw new Exception("URL страницы не указан");
        }

        String siteUrl = extractSiteUrl(url);
        String pagePath = extractPagePath(url);

        Optional<Site> configSiteOptional = sitesList.getSites().stream()
                .filter(site -> siteUrl.startsWith(site.getUrl()))
                .findFirst();

        if (configSiteOptional.isEmpty()){
            throw new Exception("Данная страница находится за пределами сайтов, указанных в конфигурационном файле");

        }

        Site configSite = configSiteOptional.get();
        Optional<searchengine.model.Site> dbSiteOptional = siteRepository.findByUrl(configSite.getUrl());


        searchengine.model.Site site;
        boolean isNewSite = false;

        if(dbSiteOptional.isPresent()){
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

        Optional<Page> pageOptional = pageRepository.findBySiteAndPath(site, pagePath);

        if (pageOptional.isPresent()){
            Page page = pageOptional.get();
            pageRepository.delete(page);
        }

        try {
            WebCrawler singlePageCrawler = new WebCrawler(site,pageRepository,siteRepository,lemmaRepository,indexRepository);

            boolean success = singlePageCrawler.crawlSinglePage(url);

            if (!success && isNewSite) {
                siteRepository.delete(site);
            }
            return  success;
        } catch (Exception e){
            log.error("Ошибка при индексации страницы {}: {}", url, e.getMessage(), e);

            if(isNewSite){
                siteRepository.delete(site);
            }
            throw new Exception("Ошибка при индексации страницы: " + e.getMessage());

        }

    }

    private void stopAllCrawlers(){
        log.info("Остановка всех краулеров");

        if (executorService != null){
            executorService.shutdownNow();
        }

        for (WebCrawler crawler: webCrawlers.values()){
            crawler.stop();
        }

        webCrawlers.clear();
        indexingInProgress.set(false);
    }

    private  String extractSiteUrl(String url){
        if(url == null || url.isEmpty()){
            return "";
        }
        try{
            java.net.URL parsedUrl = new java.net.URL(url);
            return parsedUrl.getProtocol() + "://" + parsedUrl.getHost();
        } catch (Exception e){
            return "";
        }
    }

    private  String extractPagePath(String url){
        if(url == null || url.isEmpty()){
            return "";
        }
        try{
            java.net.URL parsedUrl = new java.net.URL(url);
            String path = parsedUrl.getPath();
            return path.isEmpty() ?  "/" : path;
        } catch (Exception e){
            return "";
        }
    }


}






