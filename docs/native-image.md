# Native Image (GraalVM)

A FlashAPI application can be compiled to a native executable. FlashAPI gives Spring everything it needs, you have no hint to write.

## Build

Add the GraalVM plugin to your application, as for any Spring Boot application:

```xml
<plugin>
    <groupId>org.graalvm.buildtools</groupId>
    <artifactId>native-maven-plugin</artifactId>
</plugin>
```

Then, with a GraalVM JDK:

```bash
./mvnw -Pnative native:compile
```

The `native` profile comes from `spring-boot-starter-parent`. Without this parent, copy the one of [our test application](../src/test/minimal-app/pom.xml).

### Lazy relations

A native executable cannot create the proxies of Hibernate. If an entity has a `LAZY` `@ManyToOne` or `@OneToOne`, reading it fails with a 500 (`Generation of HibernateProxy instances at runtime is not allowed`), unless Hibernate prepares your entities during the build. Add its plugin:

```xml
<plugin>
    <groupId>org.hibernate.orm.tooling</groupId>
    <artifactId>hibernate-enhance-maven-plugin</artifactId>
    <version>${hibernate.version}</version>
    <executions>
        <execution>
            <goals><goal>enhance</goal></goals>
            <configuration><enableLazyInitialization>true</enableLazyInitialization></configuration>
        </execution>
    </executions>
</plugin>
```

With Spring Boot 4 (Hibernate 7), the plugin is `org.hibernate.orm:hibernate-maven-plugin`.

## What changes

- **Entities are found during the build.** Adding an `@FlashEntity` needs a new build, and the packages to scan are the ones known at build time.
- **A relation set by its id reads the related row.** On the JVM, FlashAPI uses a Hibernate proxy and no query. A native executable cannot create this proxy, so there is one more `SELECT`. An id that does not exist still gives a 409.

## What is tested

| | |
|---|---|
| Tested in a native executable | Spring Boot 3.4 with GraalVM 21: create, read, update, delete, soft delete, lazy relations, hooks |
| Hints present, not tested in a native executable | Spring Security, Redis, WebSocket |
| Not supported | PDF and Excel exports: JasperReports compiles Java code at run time, and Apache POI needs its own configuration |

Spring Boot 4 needs GraalVM 25. We have not tested this combination.
