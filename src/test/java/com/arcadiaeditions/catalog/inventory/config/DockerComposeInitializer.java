package com.arcadiaeditions.catalog.inventory.config;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.ComposeContainer;
import org.testcontainers.containers.wait.strategy.Wait;

public class DockerComposeInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private Logger log = LoggerFactory.getLogger(getClass());

    /**
     * Use this annotation to activate TestContainers in your test.
     */
    @Target({ElementType.TYPE})
    @Retention(RetentionPolicy.RUNTIME)
    @org.springframework.test.context.ContextConfiguration(initializers = DockerComposeInitializer.class)
    public @interface EnableDockerCompose {}

    /** port: container port (what Testcontainers exposes); hostPort: fixed host port of docker-compose.yml. */
    private record Service(String name, int port, int hostPort, String envVar, String envValueTemplate) {}

    // host ports of the test stack: default + 100 x last digit of the HTTP port 8102 (ADR 0005)
    private static final int POSTGRES_PORT = 5632;
    private static final int KAFKA_PORT = 9292;
    private static final int KAFKA_PORT_2 = 19292;
    private static final int SCHEMA_REGISTRY_PORT = 8281;
    private static final int ZOOKEEPER_PORT = 2381;

    private static final String DOCKER_COMPOSE_FILE = "./docker-compose.yml";
    private static final List<Service> SERVICES = List.of(
            new Service("postgresql", 5432, POSTGRES_PORT, "DATASOURCE_URL", "jdbc:postgresql://%s:%s/app"),
            new Service("kafka", 9092, KAFKA_PORT, "KAFKA_BOOTSTRAP_SERVERS", "%s:%s"),
            new Service("schema-registry", 8081, SCHEMA_REGISTRY_PORT, "SCHEMA_REGISTRY_URL", "http://%s:%s"));

    static String HOST = DockerClientFactory.instance().dockerHostIpAddress();
    static ComposeContainer container = new ComposeContainer(new File(DOCKER_COMPOSE_FILE))
            .withEnv("HOST", HOST)
            .withEnv("POSTGRES_PORT", String.valueOf(POSTGRES_PORT))
            .withEnv("KAFKA_PORT", String.valueOf(KAFKA_PORT))
            .withEnv("KAFKA_PORT_2", String.valueOf(KAFKA_PORT_2))
            .withEnv("SCHEMA_REGISTRY_PORT", String.valueOf(SCHEMA_REGISTRY_PORT))
            .withEnv("ZOOKEEPER_PORT", String.valueOf(ZOOKEEPER_PORT));

    static {
        for (Service service : SERVICES) {
            if ("schema-registry".equals(service.name)) {
                container.withExposedService(
                        service.name,
                        service.port,
                        Wait.forHttp("/subjects").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
            } else {
                container.withExposedService(service.name, service.port, Wait.forListeningPort());
            }
        }
    }

    static boolean isContainerRunning = false;

    @Override
    public void initialize(ConfigurableApplicationContext ctx) {
        if (isDockerComposeRunningAllServices(SERVICES)) {
            log.info("Docker Compose Containers are running from local docker-compose. Skipping TestContainers...");
        } else {
            log.info(
                    "Docker Compose Containers are not running from local docker-compose. Starting from TestContainers...");
            if (isContainerRunning) {
                log.info("Docker Compose Containers are already running from TestContainers. Skipping...");
            } else {
                log.info("Starting Docker Compose Containers from TestContainers...");
                container.start();
                isContainerRunning = true;

                for (Service service : SERVICES) {
                    int port = container.getServicePort(service.name, service.port);
                    log.info("DockerCompose exposed port for {}: {}", service.name, HOST + ":" + port);
                    log.info("DockerCompose Service {} listening: {}", service.name, isPortOpen(HOST, port));
                    if (service.envValueTemplate != null) {
                        TestPropertyValues.of(
                                        service.envVar + "=" + String.format(service.envValueTemplate, HOST, port))
                                .applyTo(ctx.getEnvironment());
                    }
                }
            }
        }
    }

    private boolean isDockerComposeRunningAllServices(List<Service> services) {
        var serviceNames = services.stream().map(Service::name).toList();
        // this service's own host ports: another project's stack must not be reused
        if (!services.stream().allMatch(service -> isPortOpen("localhost", service.hostPort))) {
            return false;
        }
        return Stream.of("docker-compose", "docker-compose.exe").anyMatch(cmd -> {
            try {
                return getDockerComposeRunningServices(cmd, "-f", DOCKER_COMPOSE_FILE, "ps", "--services")
                        .containsAll(serviceNames);
            } catch (IOException | InterruptedException e) {
                return false;
            }
        });
    }

    private static final int SERVICE_COLUMN = 3;

    public List<String> getDockerComposeRunningServices(String... command) throws IOException, InterruptedException {
        List<String> services = new ArrayList<>();
        var process = new ProcessBuilder(command).start();
        BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));

        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.isEmpty()) {
                services.add(line);
            }
        }

        process.waitFor();
        return services;
    }

    boolean isPortOpen(String host, int port) {
        try (Socket socket = new Socket(host, port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
