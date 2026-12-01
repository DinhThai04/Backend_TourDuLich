package com.sgutour.catalog.search.service;

import com.sgutour.catalog.search.dto.TourDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SqlTourSearchIntegrationTest {
    private EmbeddedDatabase database;
    private JdbcTemplate jdbc;
    private TourSearchService search;

    @BeforeEach void setUp() {
        database = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        jdbc = new JdbcTemplate(database);
        jdbc.execute("CREATE TABLE location(id INT PRIMARY KEY, city VARCHAR(80))");
        jdbc.execute("CREATE TABLE vehicles(id VARCHAR(30) PRIMARY KEY, vehicle_type VARCHAR(80))");
        jdbc.execute("CREATE TABLE prices(id INT PRIMARY KEY, adult_price DECIMAL(15,2))");
        jdbc.execute("""
                CREATE TABLE tour(id INT PRIMARY KEY, tour_program VARCHAR(30), tour_title VARCHAR(100),
                    description VARCHAR(100), base_price DECIMAL(15,2), price_id INT, departure_location_id INT,
                    destination_id INT, vehicle_id VARCHAR(30))
                """);
        jdbc.execute("""
                CREATE TABLE tour_departure(tour_id INT, departure_date TIMESTAMP, operational_status VARCHAR(30), available_seats INT)
                """);
        jdbc.update("INSERT INTO location VALUES (1,'Hà Nội'),(2,'Huế'),(3,'Hội An')");
        jdbc.update("INSERT INTO vehicles VALUES ('BUS','Xe khách')");
        jdbc.update("INSERT INTO prices VALUES (1,3200000),(2,6000000)");
        jdbc.update("""
                INSERT INTO tour VALUES
                  (1,'HUETOUR','Huế cổ kính','Vé 100% trọn gói',8000000,1,1,2,'BUS'),
                  (2,'HOIAN','Khám phá Hội An','Trải nghiệm',3000000,2,1,3,'BUS'),
                  (3,'HUE2','Huế cuối tuần','Nghỉ dưỡng',2500000,3,1,2,'BUS')
                """);
        jdbc.update("""
                INSERT INTO tour_departure VALUES
                  (1,'2026-12-01 07:00:00','OPEN',10),(1,'2026-12-01 09:00:00','OPEN',10),
                  (1,'2026-12-02 09:00:00','DRAFT',10),(1,'2026-12-03 09:00:00','OPEN',0),
                  (2,'2026-12-01 08:00:00','OPEN',4),(3,'2026-11-01 07:00:00','OPEN',15)
                """);
        var clock = Clock.fixed(Instant.parse("2026-11-20T00:00:00Z"), ZoneId.of("Asia/Ho_Chi_Minh"));
        search = new TourSearchService(new SqlTourSearchBackend(jdbc, clock, false), null);
    }

    @org.junit.jupiter.api.AfterEach void shutDown() {
        database.shutdown();
    }

    @Test void combinesExactDestinationLivePriceKeywordAndAvailableDeparture() {
        var page = search.filterByDestinationAndPriceAndDate("HUẾ", "under5", "2026-12-01", "100%", 0, 10);
        assertThat(page.getContent()).extracting(TourDocument::getId).containsExactly(1);
        assertThat(page.getContent().getFirst().getBasePrice()).isEqualByComparingTo("3200000");
        assertThat(page.getContent().getFirst().getDepartureDates()).containsExactly("2026-12-01");
        assertThat(search.filterByDestinationAndPriceAndDate("Huế", "under5", "2026-12-02", 0, 10)).isEmpty();
        assertThat(search.filterByDestinationAndPriceAndDate("Huế", "under5", "2026-12-03", 0, 10)).isEmpty();
    }

    @Test void preservesStablePageOrderingAndExactTotals() {
        var secondPage = search.findAll(1, 2);
        assertThat(secondPage.getTotalElements()).isEqualTo(3);
        assertThat(secondPage.getContent()).extracting(TourDocument::getId).containsExactly(3);
        assertThat(search.findAll(2, 2).getTotalElements()).isEqualTo(3);
    }

    @Test void syncReadsCurrentFieldsAndDeletionFromSingleCatalog() {
        jdbc.update("UPDATE tour SET tour_title='Huế cập nhật' WHERE id=1");
        jdbc.update("UPDATE prices SET adult_price=4500000 WHERE id=1");
        jdbc.update("DELETE FROM tour WHERE id=3");
        assertThat(search.sync()).isEqualTo(new TourSearchService.SyncResult(2,2,0));
        var tours = search.findAll(0, 10).getContent();
        assertThat(tours).extracting(TourDocument::getId).containsExactly(1,2);
        assertThat(tours.getFirst().getTourTitle()).isEqualTo("Huế cập nhật");
        assertThat(tours.getFirst().getBasePrice()).isEqualByComparingTo("4500000");
        assertThat(tours.getFirst().getVehicle()).isEqualTo("Xe khách");
    }
}
