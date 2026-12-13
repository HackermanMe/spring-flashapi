package com.example.minimal;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashRoute;
import io.github.hackermanme.flashapi.hooks.FlashBeforeCreate;
import io.github.hackermanme.flashapi.hooks.FlashBeforeUpdate;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.service.FlashOperations;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@SpringBootApplication
@EnableFlashApi
public class MinimalApp {

    public static void main(String[] args) {
        SpringApplication.run(MinimalApp.class, args);
    }

    @RestController
    static class Printing {
        private final FlashOperations flash;

        Printing(FlashOperations flash) {
            this.flash = flash;
        }

        @FlashRoute(entity = Book.class, operation = CrudOperation.UPDATE)
        @PostMapping("/api/books/{id}/reprint")
        String reprint(@PathVariable("id") Long id) {
            return flash.update(Book.class, id, Map.of(), book -> book.title += " (reprint)").title;
        }
    }

    @Component
    static class Titles {
        @FlashBeforeCreate
        @FlashBeforeUpdate
        public void correct(Object entity, HttpServletRequest request) {
            if (entity instanceof Book book && book.title != null) {
                book.title = Character.toUpperCase(book.title.charAt(0)) + book.title.substring(1);
                if (book.title.endsWith("!")) book.title += "!";
            }
        }
    }
}
