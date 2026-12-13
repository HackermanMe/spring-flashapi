package com.example.minimal;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.hooks.FlashBeforeCreate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.stereotype.Component;

@SpringBootApplication
@EnableFlashApi
public class MinimalApp {

    public static void main(String[] args) {
        SpringApplication.run(MinimalApp.class, args);
    }

    @Component
    static class Titles {
        @FlashBeforeCreate
        public void capitalize(Object entity, HttpServletRequest request) {
            if (entity instanceof Book book && book.title != null) {
                book.title = Character.toUpperCase(book.title.charAt(0)) + book.title.substring(1);
            }
        }
    }
}
