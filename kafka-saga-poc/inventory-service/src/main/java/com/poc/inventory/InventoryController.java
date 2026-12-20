package com.poc.inventory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/inventory")
public class InventoryController implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(InventoryController.class);
    private final ProductRepository products;
    private final ReservationRepository reservations;
    private final ProcessedMessageRepository processed;

    public InventoryController(ProductRepository products, ReservationRepository reservations,
                               ProcessedMessageRepository processed) {
        this.products = products;
        this.reservations = reservations;
        this.processed = processed;
    }

    /** Seed data: P1 plenty, P2 a few, P3 out of stock (=> INVENTORY_FAILED). */
    @Override
    public void run(String... args) {
        if (products.count() == 0) resetStock();
    }

    private void seed(String id, String name, int stock) {
        products.findById(id).ifPresentOrElse(p -> p.setStock(stock),
                () -> products.save(new Product(id, name, stock)));
    }

    @GetMapping
    public Map<String, Object> state() {
        return Map.of("products", products.findAll(),
                "reservations", reservations.findAll(),
                "processedMessageIds", processed.findAll().stream().map(ProcessedMessage::getMessageId).toList());
    }

    @PostMapping("/reset")
    @Transactional
    public List<Product> resetStock() {
        reservations.deleteAll();
        processed.deleteAll();
        // Update existing rows instead of saving new Product objects: because of @Version, a "new" object
        // is INSERTed, which fails with a duplicate key when the product already exists.
        seed("P1", "Keyboard", 100);
        seed("P2", "Monitor", 5);
        seed("P3", "Graphics card", 0);
        log.info("[INVENTORY] stock reset: P1=100, P2=5, P3=0");
        return products.findAll();
    }
}
