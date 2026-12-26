package com.example.lists;

import org.springframework.test.context.TestPropertySource;

/** The same answers with the default of Spring Boot. */
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:open-lists;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=true"
})
class ListsWithOpenInViewTest extends ListsWithoutOpenInViewTest {
}
