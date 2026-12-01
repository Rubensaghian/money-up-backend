package com.moneyup.backend.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Client-side routes of the React app (MoneyUp/src/App.tsx): a refresh must return index.html. */
@Controller
public class SpaRoutes {
    // shortcut: explicit list, add a path here and in SecurityConfig-permit when App.tsx gains a route
    public static final String[] PATHS = {
            "/", "/login", "/signup", "/accounts", "/budget", "/cashflow", "/settings", "/transactions",
            "/profile", "/reset-password"};

    @GetMapping({"/login", "/signup", "/accounts", "/budget", "/cashflow", "/settings", "/transactions",
            "/profile", "/reset-password"})
    public String index() {
        return "forward:/index.html";
    }
}
