package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
import searchengine.config.SearchConfig;
import searchengine.dto.search.SearchData;
import searchengine.dto.search.SearchResponse;
import searchengine.model.*;

import searchengine.repository.IndexRepository;
import searchengine.repository.LemmaRepository;
import searchengine.repository.PageRepository;
import searchengine.repository.SiteRepository;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
public class SearchService {

    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final PageRepository pageRepository;
    private final SiteRepository siteRepository;
    private final LemmaFinder lemmaFinder;
    private final SearchConfig searchConfig;

    public SearchService(LemmaRepository lemmaRepository,
                         IndexRepository indexRepository,
                         PageRepository pageRepository,
                         SiteRepository siteRepository,
                         LemmaFinder lemmaFinder,
                         SearchConfig searchConfig) {
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.pageRepository = pageRepository;
        this.siteRepository = siteRepository;
        this.lemmaFinder = lemmaFinder;
        this.searchConfig = searchConfig;
    }

    public SearchResponse search(String query, String siteUrl, int offset, int limit) {
        log.info("Поиск: '{}'", query);
        SearchResponse response = new SearchResponse();

        if (query == null || query.trim().isEmpty()) {
            response.setResult(false);
            response.setError("Задан пустой поисковый запрос");
            return response;
        }

        Set<String> queryLemmas = lemmaFinder.getLemmaSet(query);
        if (queryLemmas.isEmpty()) {
            response.setResult(true);
            response.setCount(0);
            response.setData(Collections.emptyList());
            return response;
        }

        searchengine.model.Site targetSite = null;
        if (siteUrl != null && !siteUrl.isBlank()) {
            targetSite = siteRepository.findByUrl(siteUrl).orElse(null);
            if (targetSite == null) {
                response.setResult(false);
                response.setError("Указанный сайт не найден");
                return response;
            }
        }

        List<Lemma> lemmas = getFilteredLemmas(queryLemmas, targetSite);
        if (lemmas.isEmpty()) {
            response.setResult(true);
            response.setCount(0);
            response.setData(Collections.emptyList());
            return response;
        }

        List<Page> pages = findPagesContainingAllLemmas(lemmas);

        List<SearchData> searchResults = calculateRelevance(pages, lemmas, query);

        normalizeRelevance(searchResults);

        searchResults.sort(Comparator.comparing(SearchData::getRelevance).reversed());

        int totalCount = searchResults.size();
        int fromIndex = Math.min(offset, totalCount);
        int toIndex = Math.min(offset + limit, totalCount);

        response.setResult(true);
        response.setCount(totalCount);
        response.setData(searchResults.subList(fromIndex, toIndex));

        log.info("Результатов найдено: {}", totalCount);
        return response;
    }

    private List<Lemma> getFilteredLemmas(Set<String> queryLemmas, searchengine.model.Site site) {
        List<Lemma> allLemmas = new ArrayList<>();

        for (String lemmaText : queryLemmas) {
            if (site != null) {
                lemmaRepository.findBySiteAndLemma(site, lemmaText)
                        .ifPresent(allLemmas::add);
            } else {
                allLemmas.addAll(lemmaRepository.findByLemma(lemmaText));
            }
        }

        long totalPages = site != null ? pageRepository.countBySite(site) : pageRepository.count();
        double freqThreshold = Math.max(0.0, Math.min(1.0, searchConfig.getMaxLemmaPercent()));
        double frequencyThreshold = totalPages * freqThreshold;

        return allLemmas.stream()
                .filter(l -> (double) l.getFrequency() < frequencyThreshold)
                .sorted(Comparator.comparing(Lemma::getFrequency))
                .collect(Collectors.toList());
    }

    private List<Page> findPagesContainingAllLemmas(List<Lemma> lemmas) {
        if (lemmas.isEmpty()) return Collections.emptyList();

        Lemma rarest = lemmas.get(0);
        Set<Page> pages = indexRepository.findByLemma(rarest).stream()
                .map(Index::getPage)
                .collect(Collectors.toSet());

        for (int i = 1; i < lemmas.size(); i++) {
            Lemma lemma = lemmas.get(i);
            Set<Page> pagesWithLemma = indexRepository.findByLemma(lemma).stream()
                    .map(Index::getPage)
                    .collect(Collectors.toSet());
            pages.retainAll(pagesWithLemma);
        }
        return new ArrayList<>(pages);
    }

    private List<SearchData> calculateRelevance(List<Page> pages, List<Lemma> lemmas, String query) {
        List<SearchData> results = new ArrayList<>();

        for (Page page : pages) {
            float absoluteRelevance = 0f;

            for (Lemma lemma : lemmas) {
                Optional<Index> indexOpt = indexRepository.findByPageAndLemma(page, lemma);
                if (indexOpt.isPresent()) {
                    absoluteRelevance += indexOpt.get().getRank();
                }
            }

            SearchData dto = new SearchData();
            dto.setSite(page.getSite().getUrl());
            dto.setSiteName(page.getSite().getName());
            dto.setUri(page.getPath());
            dto.setTitle(extractTitle(page.getContent()));
            dto.setSnippet(createSnippet(page.getContent(), query));
            dto.setRelevance(absoluteRelevance);

            results.add(dto);
        }
        return results;
    }

    private void normalizeRelevance(List<SearchData> searchResults) {
        if (searchResults.isEmpty()) return;

        float maxRelevance = searchResults.stream()
                .max(Comparator.comparing(SearchData::getRelevance))
                .map(SearchData::getRelevance)
                .orElse(1.0f);

        if (maxRelevance > 0) {
            searchResults.forEach(result ->
                    result.setRelevance(result.getRelevance() / maxRelevance));
        }
    }

    private String extractTitle(String html) {
        try {
            String title = Jsoup.parse(html).title();
            return title == null || title.isEmpty() ? "Без заголовка" : title;
        } catch (Exception e) {
            return "Без заголовка";
        }
    }

    private String createSnippet(String html, String query) {
        String text = lemmaFinder.cleanHtml(html);
        String lowerText = text.toLowerCase(Locale.ROOT);

        String[] queryWords = Arrays.stream(query.split("\\s+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);

        int minIndex = -1;
        for (String word : queryWords) {
            if (word.length() <= 2) continue;
            String w = word.toLowerCase(Locale.ROOT);
            int idx = lowerText.indexOf(w);
            if (idx != -1 && (minIndex == -1 || idx < minIndex)) {
                minIndex = idx;
            }
        }

        int snippetLength = 200;
        int start = (minIndex == -1) ? 0 : Math.max(0, minIndex - 100);
        int end = Math.min(text.length(), start + snippetLength);

        String snippet = text.substring(start, end);
        if (start > 0) snippet = "..." + snippet;
        if (end < text.length()) snippet += "...";

        for (String word : queryWords) {
            if (word.length() <= 2) continue;
            String escaped = Pattern.quote(word);
            Pattern p = Pattern.compile("(?i)\\b" + escaped + "\\b");
            Matcher m = p.matcher(snippet);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String found = m.group();
                m.appendReplacement(sb, "<b>" + found + "</b>");
            }
            m.appendTail(sb);
            snippet = sb.toString();
        }

        return snippet;
    }
}
