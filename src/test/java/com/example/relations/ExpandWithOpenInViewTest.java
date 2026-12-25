package com.example.relations;

import org.springframework.test.context.TestPropertySource;

/** The same answers, and as few queries, with the default of Spring Boot. */
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:open-view;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=true"
})
class ExpandWithOpenInViewTest extends ExpandWithoutOpenInViewTest {
}
