package searchengine.services;

public interface IndexingService {
    boolean isIndexingInProgress();
    void startIndexing() throws Exception;
    boolean stopIndexing();
    boolean indexPage(String url) throws  Exception;

}
