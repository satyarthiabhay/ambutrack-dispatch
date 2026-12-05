package com.ambutrack.api.api.tracking;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class DemoPageController {
    @GetMapping({"/demo", "/demo/"})
    public String demo() {
        return "forward:/demo/index.html";
    }

    @GetMapping({"/app", "/app/"})
    public String app() {
        return "forward:/app/index.html";
    }
}
