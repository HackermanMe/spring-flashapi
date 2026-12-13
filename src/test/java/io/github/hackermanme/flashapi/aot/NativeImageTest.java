package io.github.hackermanme.flashapi.aot;

import io.github.hackermanme.flashapi.TestApplication;
import io.github.hackermanme.flashapi.entity.Product;
import io.github.hackermanme.flashapi.registry.EntityScanner;
import org.junit.jupiter.api.Test;
import org.springframework.aot.generate.GeneratedFiles.Kind;
import org.springframework.aot.generate.GenerationContext;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.core.io.support.SpringFactoriesLoader;

import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The executable itself is built and called from src/test/minimal-app. */
class NativeImageTest {

    @Test
    void theEntitiesAreListedAndOpenedToReflectionAtBuildTime() throws Exception {
        var beans = new DefaultListableBeanFactory();
        beans.registerBeanDefinition("app", new RootBeanDefinition(TestApplication.class));
        var files = new InMemoryGeneratedFiles();
        var hints = new RuntimeHints();
        var generation = mock(GenerationContext.class);
        when(generation.getGeneratedFiles()).thenReturn(files);
        when(generation.getRuntimeHints()).thenReturn(hints);

        new FlashAotProcessor().processAheadOfTime(beans).applyTo(generation, null);

        assertThat(files.getGeneratedFileContent(Kind.RESOURCE, EntityScanner.ENTITIES_FILE).lines())
                .contains(Product.class.getName()).hasSameSizeAs(EntityScanner.findEntities(Product.class.getPackageName()));
        for (Field field : Product.class.getDeclaredFields()) {
            assertThat(RuntimeHintsPredicates.reflection().onField(field)).accepts(hints);
        }
        assertThat(RuntimeHintsPredicates.reflection()
                .onConstructor(Product.class.getDeclaredConstructor()).invoke()).accepts(hints);
        assertThat(RuntimeHintsPredicates.resource().forResource(EntityScanner.ENTITIES_FILE)).accepts(hints);
    }

    @Test
    void anApplicationWithoutFlashApiGetsNothing() {
        assertThat(new FlashAotProcessor().processAheadOfTime(new DefaultListableBeanFactory())).isNull();
    }

    @Test
    void springFindsBothExtensions() {
        var loader = SpringFactoriesLoader.forResourceLocation("META-INF/spring/aot.factories");
        assertThat(loader.load(org.springframework.aot.hint.RuntimeHintsRegistrar.class))
                .hasAtLeastOneElementOfType(FlashRuntimeHints.class);
        assertThat(loader.load(org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor.class))
                .hasAtLeastOneElementOfType(FlashAotProcessor.class);
    }
}
