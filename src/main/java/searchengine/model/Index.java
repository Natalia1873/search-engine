package searchengine.model;

import lombok.Data;
import lombok.NoArgsConstructor;

import javax.persistence.*;


@Data
@NoArgsConstructor
@Entity
@Table(name = "search_index", indexes = {
        @javax.persistence.Index(name="idx_index_page_id", columnList = "page_id"),
        @javax.persistence.Index(name="idx_index_lemma_id", columnList = "lemma_id")
})
public class Index {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne
    @JoinColumn(name="page_id", nullable = false)
    private Page page;

    @ManyToOne
    @JoinColumn(name = "lemma_id", nullable = false)
    private Lemma lemma;

    @Column(name="rank_value", nullable = false)
    private Float rank;



}
