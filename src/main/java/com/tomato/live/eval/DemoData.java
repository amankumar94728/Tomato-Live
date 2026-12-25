package com.tomato.live.eval;

import com.tomato.live.common.TomatoProperties;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sample restaurants and public sign-ins, so the website is usable straight after a deploy.
 * Only with DEMO_DATA_ENABLED=true. They live in Mysuru, far outside the dispatch radius of the
 * Bengaluru coordinates used elsewhere, so a visitor trying the rider app never gets a test's offers.
 */
@Component
public class DemoData {
    private static final String PASSWORD = "tomato-demo"; // public on purpose; there is no demo admin
    private static final double LAT = 12.3052, LNG = 76.6552;

    private record Kitchen(String name, double north, double east, int prepMinutes, Map<String, String> menu) {}

    private final TomatoProperties props;
    private final JdbcClient db;
    private final PasswordEncoder passwords;

    public DemoData(TomatoProperties props, JdbcClient db, PasswordEncoder passwords) {
        this.props = props;
        this.db = db;
        this.passwords = passwords;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void seed() {
        if (!props.demoDataEnabled()) return;
        String hash = passwords.encode(PASSWORD);
        user("customer", "CUSTOMER", "Demo Customer", hash, LAT + 0.008, LNG - 0.012);
        UUID rider = user("rider", "RIDER", "Demo Rider", hash, LAT, LNG);
        if (rider != null) db.sql("insert into riders (id, capacity) values (?, 2)").param(rider).update();

        for (Kitchen k : new Kitchen[] {
                new Kitchen("Dosa Junction", 0.004, 0.003, 12, menu("Mysore Masala Dosa", "110", "Ghee Roast Dosa", "130", "Idli Sambar", "70", "Medu Vada", "80", "Filter Coffee", "40")),
                new Kitchen("Basil and Clay", -0.006, 0.010, 18, menu("Margherita Pizza", "299", "Farmhouse Pizza", "379", "Garlic Bread", "149", "Garden Salad", "189", "Tiramisu", "220")),
                new Kitchen("Biryani Bureau", 0.011, -0.004, 22, menu("Chicken Dum Biryani", "289", "Veg Biryani", "229", "Mirchi Curry", "159", "Raita", "49", "Double Ka Meetha", "119")),
                new Kitchen("The Paneer Project", -0.003, -0.011, 16, menu("Paneer Butter Masala", "249", "Kadai Paneer", "259", "Butter Naan", "49", "Jeera Rice", "139", "Gulab Jamun", "89")),
                new Kitchen("Wok Street", 0.001, 0.016, 14, menu("Hakka Noodles", "189", "Chilli Garlic Noodles", "199", "Veg Fried Rice", "179", "Manchurian Curry", "209", "Lemon Iced Tea", "89")),
                new Kitchen("Bun and Bean", -0.012, -0.002, 10, menu("Smash Burger", "219", "Crispy Paneer Burger", "199", "Caesar Salad", "229", "Cold Coffee", "129", "Chocolate Mousse", "149"))}) {
            UUID id = user(k.name().toLowerCase().replace(' ', '-'), "RESTAURANT", k.name(), hash, LAT + k.north(), LNG + k.east());
            if (id == null) continue;
            db.sql("insert into restaurants (id, name, lat, lng, prep_minutes) values (?,?,?,?,?)")
                    .params(id, k.name(), LAT + k.north(), LNG + k.east(), k.prepMinutes()).update();
            k.menu().forEach((item, price) -> db.sql("insert into menu_items (id, restaurant_id, name, price) values (?,?,?,?)")
                    .params(UUID.randomUUID(), id, item, new BigDecimal(price)).update());
        }
    }

    /** Null when the account already exists, so restarts and parallel instances change nothing. */
    private UUID user(String mailbox, String role, String name, String hash, double lat, double lng) {
        UUID id = UUID.randomUUID();
        int added = db.sql("insert into users (id, role, name, email, password_hash, lat, lng) values (?,?,?,?,?,?,?) on conflict (email) do nothing")
                .params(id, role, name, mailbox + "@demo.tomato.local", hash, lat, lng).update();
        return added == 1 ? id : null;
    }

    private static Map<String, String> menu(String... pairs) {
        Map<String, String> menu = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) menu.put(pairs[i], pairs[i + 1]);
        return menu;
    }
}
