
package searchengine.controllers;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import searchengine.dto.statistics.StatisticsResponse;
import searchengine.services.IndexingService;
import searchengine.services.StatisticsService;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ApiController {

    private final StatisticsService statisticsService;
    private final IndexingService indexingService;

    @GetMapping("/statistics")
    public ResponseEntity<StatisticsResponse> statistics() {
        return ResponseEntity.ok(statisticsService.getStatistics());
    }

    @GetMapping("/startIndexing")
    public ResponseEntity<Map<String, Object>> startIndexing() {
        Map<String, Object> response = new HashMap<>();

        try {
            if (indexingService.isIndexingInProgress()) {
                response.put("result", false);
                response.put("error", "Индексация уже запущена");
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
            }

            indexingService.startIndexing();
            response.put("result", true);
            return ResponseEntity.ok(response);

        } catch (IllegalArgumentException iae) {
            response.put("result", false);
            response.put("error", iae.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
        } catch (Exception e) {
            response.put("result", false);
            response.put("error", "Внутренняя ошибка сервера: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }

    @GetMapping("/stopIndexing")
    public ResponseEntity<Map<String, Object>> stopIndexing() {
        Map<String, Object> response = new HashMap<>();

        try {
            if (!indexingService.isIndexingInProgress()) {
                response.put("result", false);
                response.put("error", "Индексация не запущена");
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
            }
            indexingService.stopIndexing();
            response.put("result", true);
            return ResponseEntity.ok(response);

        } catch (Exception e) {
            response.put("result", false);
            response.put("error", "Внутренняя ошибка сервера: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }

    @PostMapping("/indexPage")
    public ResponseEntity<Map<String, Object>> indexPage(@RequestParam String url) {
        Map<String, Object> response = new HashMap<>();

        try {
            boolean ok = indexingService.indexPage(url);
            if (!ok) {
                response.put("result", false);
                response.put("error", "Данная страница находится за пределами сайтов, указанных в конфигурационном файле");
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
            }
            response.put("result", true);
            return ResponseEntity.ok(response);

        } catch (IllegalArgumentException iae) {
            response.put("result", false);
            response.put("error", iae.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
        } catch (Exception e) {
            response.put("result", false);
            response.put("error", "Внутренняя ошибка сервера: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }
}