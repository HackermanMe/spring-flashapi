package io.github.hackermanme.flashapi.hooks;

import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import io.github.hackermanme.flashapi.registry.EntityFields;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Registry that scans Spring beans for lifecycle hook methods.
 * Hooks are loaded once at startup and indexed by type for fast lookup.
 */
public class HookRegistry implements SmartInitializingSingleton {

    private static final Logger logger = LoggerFactory.getLogger(HookRegistry.class);

    private static final List<Class<? extends Annotation>> HOOK_TYPES = List.of(
            FlashBeforeCreate.class, FlashAfterCreate.class, FlashBeforeUpdate.class,
            FlashAfterUpdate.class, FlashBeforeDelete.class, FlashAfterDelete.class);

    private final Map<Class<? extends Annotation>, List<EntityHook>> hooks = new HashMap<>();
    private final ApplicationContext applicationContext;

    public HookRegistry(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    /** Once every bean exists: a hook may itself depend on the services that run the hooks. */
    @Override
    public void afterSingletonsInstantiated() {
        var beans = (ConfigurableListableBeanFactory) applicationContext.getAutowireCapableBeanFactory();
        for (String beanName : applicationContext.getBeanDefinitionNames()) {
            // a scoped hook is called through its proxy, which is a bean of its own
            if (ScopedProxyUtils.isScopedTarget(beanName)) continue;
            // the class behind a proxy, which carries the annotations
            Class<?> type = AutoProxyUtils.determineTargetClass(beans, beanName);
            if (type == null) continue;
            for (Method method : ClassUtils.getUserClass(type).getDeclaredMethods()) {
                for (Class<? extends Annotation> hookType : HOOK_TYPES) {
                    // only now is the bean needed: if it cannot be created, starting without its rules is not an option
                    if (method.isAnnotationPresent(hookType)) register(applicationContext.getBean(beanName), method, hookType);
                }
            }
        }

        logger.info("Lifecycle hooks registered: BeforeCreate={}, AfterCreate={}, BeforeUpdate={}, AfterUpdate={}, BeforeDelete={}, AfterDelete={}",
                hooks.getOrDefault(FlashBeforeCreate.class, List.of()).size(),
                hooks.getOrDefault(FlashAfterCreate.class, List.of()).size(),
                hooks.getOrDefault(FlashBeforeUpdate.class, List.of()).size(),
                hooks.getOrDefault(FlashAfterUpdate.class, List.of()).size(),
                hooks.getOrDefault(FlashBeforeDelete.class, List.of()).size(),
                hooks.getOrDefault(FlashAfterDelete.class, List.of()).size()
        );
    }

    private void register(Object bean, Method method, Class<? extends Annotation> annotationClass) {
        // Validate signature: (Object entity, HttpServletRequest request)
        Class<?>[] paramTypes = method.getParameterTypes();
        if (paramTypes.length != 2 || paramTypes[0] != Object.class || paramTypes[1] != HttpServletRequest.class) {
            logger.warn("Hook method {} in {} has invalid signature. Expected: void method(Object, HttpServletRequest)",
                    method.getName(), bean.getClass().getName());
            return;
        }

        Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());
        invocable.setAccessible(true);
        EntityHook hook = (entity, request) -> {
            try {
                invocable.invoke(bean, entity, request);
            } catch (InvocationTargetException e) {
                // keep the hook's own exception: it decides the HTTP status
                if (e.getCause() instanceof RuntimeException cause) throw cause;
                throw new HookExecutionException("Hook execution failed: " + method.getName(), e.getCause());
            } catch (IllegalAccessException e) {
                throw new HookExecutionException("Hook execution failed: " + method.getName(), e);
            }
        };

        hooks.computeIfAbsent(annotationClass, k -> new ArrayList<>()).add(hook);
        logger.info("Registered {} hook: {}.{}", annotationClass.getSimpleName(), bean.getClass().getSimpleName(), method.getName());
    }

    /**
     * Invoke all hooks of the given type.
     */
    public void invokeHooks(Class<? extends Annotation> hookType, Object entity, HttpServletRequest request) {
        List<EntityHook> hookList = hooks.get(hookType);
        if (hookList == null || hookList.isEmpty()) {
            return;
        }

        EntityFields.change(entity, () -> hookList.forEach(hook -> invoke(hook, hookType, entity, request)));
    }

    private void invoke(EntityHook hook, Class<? extends Annotation> hookType, Object entity, HttpServletRequest request) {
        try {
            hook.execute(entity, request);
        } catch (RuntimeException e) {
            logger.debug("Hook {} rejected the operation: {}", hookType.getSimpleName(), e.getMessage());
            throw e;
        } catch (Exception e) {
            throw new HookExecutionException("Hook execution failed for " + hookType.getSimpleName(), e);
        }
    }
}
