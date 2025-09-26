package searchengine.controllers;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import searchengine.dto.search.SearchResponse;
import searchengine.services.SearchService;

@RestController
@RequestMapping("/api")
@Slf4j
@RequiredArgsConstructor
public class SearchController {

    private final SearchService searchService;

    @GetMapping("/search")
    private ResponseEntity<SearchResponse> search (
            @RequestParam String query,
            @RequestParam (required = false) String site,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "20") int limit
    ){
        log.info("Запрос поиска: query='{}', site='{}', offset={}, limit={}",
                query, site, offset, limit);

        SearchResponse response = searchService.search(query, site, offset, limit);

        return ResponseEntity.ok(response);
    }
}
