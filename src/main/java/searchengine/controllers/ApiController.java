package searchengine.controllers;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import searchengine.dto.statistics.StatisticsResponse;
import searchengine.model.Page;
import searchengine.services.IndexingService;
import searchengine.services.StatisticsService;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ApiController {

    private final StatisticsService statisticsService;
    private final IndexingService indexingService;

    public ApiController(StatisticsService statisticsService, IndexingService indexingService) {
        this.statisticsService = statisticsService;
        this.indexingService = indexingService;
    }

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
                return ResponseEntity.ok(response);
            }

            indexingService.startIndexing();
            response.put("result", true);
            return ResponseEntity.ok(response);

        } catch (Exception e) {
            response.put("result", false);
            response.put("error", e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }

    @GetMapping("/stopIndexing")
    public ResponseEntity<Map<String,Object>> stopIndexing(){
        Map<String, Object> response = new HashMap<>();

        try{
            if (!indexingService.isIndexingInProgress()) {
                response.put("result", false);
                response.put("error", "Индексация не запущена");
                return  ResponseEntity.ok(response);
            }
            indexingService.stopIndexing();
            response.put("result", true);
            return ResponseEntity.ok(response);

        } catch (Exception e){
            response.put("result", false);
            response.put("error", e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);

        }
    }

    @PostMapping("/indexPage")
    public ResponseEntity<Map<String, Object>> indexPage(@RequestParam String url){
        Map<String,Object> response = new HashMap<>();

        try{
            if(!indexingService.indexPage(url)){
                response.put("result", false);
                response.put("error", "Данная страница находится за пределами сайтов, указанных в конфигурационном файле");
                return ResponseEntity.ok(response);
            }
            response.put("result", true);
            return ResponseEntity.ok(response);
        } catch (Exception e){
            response.put("result", false);
            response.put("error", e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);

        }

    }

}
