package com.emi.research_agent.store.entity;

import com.emi.research_agent.store.ResearchStore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "pages", uniqueConstraints = {
        @UniqueConstraint(
                name = "uq_pages_run_url_hash",
                columnNames = {"run_id", "url_hash"})
})
public class PageEntity {
    @Id
    @Column(name = "page_id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private RunEntity run;

    @Column(name = "url_hash", nullable = false, length = 128)
    private String urlHash;

    @Column(name = "url", nullable = false, columnDefinition = "TEXT")
    private String url;

    @Column(name = "title", nullable = false, columnDefinition = "TEXT")
    private String title;

    @Column(name = "page_text", nullable = false, columnDefinition = "TEXT")
    private String pageText;

    @Column(name = "published_date")
    private LocalDate publishedDate;

    @Column(name = "retrieved_at", nullable = false)
    private Instant retrievedAt;

    protected PageEntity() {
    }

    public PageEntity(ResearchStore.PageRecord page, RunEntity run) {
        this.id = page.id();
        this.run = run;
        this.urlHash = page.urlHash();
        this.url = page.url();
        this.title = page.title();
        this.pageText = page.pageText();
        this.publishedDate = page.publishedDate();
        this.retrievedAt = page.retrievedAt();
    }

    public ResearchStore.PageRecord toRecord() {
        return new ResearchStore.PageRecord(
                id,
                run.getId(),
                urlHash,
                url,
                title,
                pageText,
                publishedDate,
                retrievedAt);
    }
}
