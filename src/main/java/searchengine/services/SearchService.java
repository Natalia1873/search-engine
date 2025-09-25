package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
import searchengine.dto.search.SearchData;
import searchengine.dto.search.SearchResponse;
import searchengine.model.Index;
import searchengine.model.Lemma;
import searchengine.model.Page;
import searchengine.model.Site;
import searchengine.repository.IndexRepository;
import searchengine.repository.LemmaRepository;
import searchengine.repository.PageRepository;
import searchengine.repository.SiteRepository;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
public class SearchService {
    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final PageRepository pageRepository;
    private final SiteRepository siteRepository;
    private final LemmaFinder lemmaFinder;

    public SearchService(LemmaRepository lemmaRepository,
                         IndexRepository indexRepository,
                         PageRepository pageRepository,
                         SiteRepository siteRepository,
                         LemmaFinder lemmaFinder) {
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.pageRepository = pageRepository;
        this.siteRepository = siteRepository;
        this.lemmaFinder = lemmaFinder;
    }

    public SearchResponse search(String query, String siteUrl, int offset, int limit){
        log.info("Начинаем поиск по запросу: '{}'", query);
        SearchResponse response = new SearchResponse();

        if(query==null || query.trim().isEmpty()){
            response.setResult(false);
            response.setError("Задан пустой поисковый запрос");
            return  response;
        }

        Set<String> queryLemmas = lemmaFinder.getLemmaSet(query);
        if(queryLemmas.isEmpty()){
            response.setResult(false);
            response.setCount(0);
            response.setData(Collections.emptyList());
            return response;
        }

        Site targetSite = null;
        if(targetSite != null && !siteUrl.isBlank()){
            targetSite = siteRepository.findByUrl(siteUrl).orElse(null);
            if(targetSite==null){
                response.setResult(false);
                response.setError("Указанный сайт не найден");
                return response;
            }
        }
        List<Lemma> lemmas = getFilteredLemmas(queryLemmas, targetSite);
        if(lemmas.isEmpty()){
            response.setResult(true);
            response.setCount(0);
            response.setData(Collections.emptyList());
            return  response;
        }

        List<Page> pages = findPagesContainingAllLemmas(lemmas);

        List<SearchData> searchResults = calculateRelevance(pages, lemmas, query);

        searchResults.sort(Comparator.comparing(SearchData::getRelevance).reversed());

        int totalCount = searchResults.size();
        int fromIndex = Math.min(offset, totalCount);
        int toIndex = Math.min(offset + limit, totalCount);

        response.setResult(true);
        response.setCount(totalCount);
        response.setData(searchResults.subList(fromIndex, toIndex));

        log.info("Поиск завершен. Найдено результатов: {}", totalCount);
        return  response;

    }

    private List<Lemma> getFilteredLemmas(Set<String> queryLemmas, Site site){
        List<Lemma> allLemmas = new ArrayList<>();

        for (String lemmaText : queryLemmas){
            if(site != null){
                lemmaRepository.findBySiteAndLemma(site, lemmaText)
                        .ifPresent(allLemmas::add);
            }else{
                allLemmas.addAll(lemmaRepository.findByLemma(lemmaText));
            }
        }

        long totalPages = pageRepository.count();
        double frequencyThreshold = totalPages * 0.8;

        return allLemmas.stream()
                .filter(l -> l.getFrequency() < frequencyThreshold)
                .sorted(Comparator.comparing(Lemma::getFrequency))
                .toList();
    }

    private List<Page> findPagesContainingAllLemmas(List<Lemma> lemmas){
        if(lemmas.isEmpty()) return Collections.emptyList();

        Lemma rarest = lemmas.get(0);
        Set<Page> pages = indexRepository.findByLemma(rarest).stream()
                .map(Index::getPage)
                .collect(Collectors.toSet());


        for(int i = 1; i < lemmas.size(); i++) {
            Lemma lemma = lemmas.get(i);
            Set<Page> pagesWithLemma = indexRepository.findByLemma(lemma).stream()
                    .map(Index::getPage)
                    .collect(Collectors.toSet());
            pages.retainAll(pagesWithLemma);
        }
        return new ArrayList<>(pages);

    }
    private  List<SearchData> calculateRelevance(List<Page> pages, List<Lemma> lemmas,String query){
        List<SearchData> results = new ArrayList<>();

        for (Page page: pages){
            float relevance = 0f;

            for(Lemma lemma : lemmas){
                Optional<Index> indexOpt =indexRepository.findByPageAndLemma(page, lemma);
                if (indexOpt.isPresent()){
                    relevance += indexOpt.get().getRank();
            }
        }

            SearchData dto = new SearchData();
            dto.setSite(page.getSite().getUrl());
            dto.setSiteName(page.getSite().getName());
            dto.setUrl(page.getPath());
            dto.setTitle(extractTitle(page.getContent()));
            dto.setSnippet(createSnippet(page.getContent(),query));
            dto.setRelevance(relevance);

            results.add(dto);
        }
        return results;
    }
    private String extractTitle(String html) {
        try{
            String title = Jsoup.parse(html).title();
            return  title.isEmpty() ? "Без заголовка" : title;
        } catch (Exception e){
            return "Без заголовка";
        }
    }

    private String createSnippet(String html, String query){
        String text = lemmaFinder.cleanHtml(html);
        String lowerText = text.toLowerCase();
        String[] queryWords = query.toLowerCase().split("\\s+");

        int minIndex = lowerText.length();

        for(String word: queryWords){
            if (word.length() > 2){
                int index = lowerText.indexOf(word);
                if (index != -1 && index < minIndex){
                    minIndex = index;
                }
            }
        }
        int snippetLength = 200;
        int start = Math.max(0, minIndex - 100);
        int end = Math.min(text.length(), start + snippetLength);

        String snippet = text.substring(start, end);
        if (start > 0) snippet = "..." + snippet;
        if (end < text.length()) snippet += "...";

        for (String word: queryWords){
            if (word.length() > 2) {
                snippet = snippet.replaceAll("?i" + word, "<b>" + word + "</b>");
            }
        }
        return snippet;

    }
}
