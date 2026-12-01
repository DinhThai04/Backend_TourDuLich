package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.tour.service.SearchCatalogSnapshot;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SearchCatalogController {
    private final SearchCatalogSnapshot catalog;

    public SearchCatalogController(SearchCatalogSnapshot catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/tours/search-snapshot")
    public ResponseEntity<SearchCatalogSnapshot.Snapshot> snapshot() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(catalog.read());
    }
}
