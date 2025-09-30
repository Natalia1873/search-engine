package searchengine.services;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import searchengine.config.SitesList;
import searchengine.dto.statistics.DetailedStatisticsItem;
import searchengine.dto.statistics.StatisticsData;
import searchengine.dto.statistics.StatisticsResponse;
import searchengine.dto.statistics.TotalStatistics;
import searchengine.model.Site;
import searchengine.model.Status;
import searchengine.repository.LemmaRepository;
import searchengine.repository.PageRepository;
import searchengine.repository.SiteRepository;


import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class StatisticsServiceImpl implements StatisticsService {

    private final SiteRepository siteRepository;
    private final PageRepository pageRepository;
    private final LemmaRepository lemmaRepository;
    private final SitesList sites;

    @Override
    public StatisticsResponse getStatistics() {
        TotalStatistics total = new TotalStatistics();
        total.setSites(sites.getSites().size());

        boolean indexing = siteRepository.existsByStatus(Status.INDEXING);
        total.setIndexing(indexing);

        List<DetailedStatisticsItem> detailed = new ArrayList<>();

        int totalPages = 0;
        int totalLemmas = 0;

        for (searchengine.config.Site configSite : sites.getSites()) {
            DetailedStatisticsItem item = new DetailedStatisticsItem();
            item.setName(configSite.getName());
            item.setUrl(configSite.getUrl());

            Optional<Site> siteOptional = siteRepository.findByUrl(configSite.getUrl());

            if (siteOptional.isPresent()) {
                Site site = siteOptional.get();

                long pages = pageRepository.countBySite(site);
                int lemmas = lemmaRepository.countBySite(site);

                item.setPages((int) pages);
                item.setLemmas(lemmas);
                item.setStatus(site.getStatus().toString());
                item.setError(site.getLastError() != null ? site.getLastError() : "");
                item.setStatusTime(site.getStatusTime()
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli());

                totalPages += pages;
                totalLemmas += lemmas;
            } else {
                // сайт ещё не индексировался
                item.setPages(0);
                item.setLemmas(0);
                item.setStatus(Status.FAILED.toString());
                item.setError("Сайт ещё не индексировался");
                item.setStatusTime(System.currentTimeMillis());
            }

            detailed.add(item);
        }

        total.setPages(totalPages);
        total.setLemmas(totalLemmas);

        StatisticsData data = new StatisticsData();
        data.setTotal(total);
        data.setDetailed(detailed);

        StatisticsResponse response = new StatisticsResponse();
        response.setResult(true);
        response.setStatistics(data);

        return response;
    }
}
