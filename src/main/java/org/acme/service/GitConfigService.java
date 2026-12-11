package org.acme.service;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.acme.dto.ConfigResponse;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Сервис синхронизации настроек из Git-репозитория и сборки итогового конфига
 * для пары (application, profile).
 *
 * Идея архитектуры:
 * 1. Держим локальный клон репозитория на диске и периодически обновляем его через git fetch + git reset --hard.
 * 2. Храним в памяти неизменяемый (по сути) снимок состояния ConfigSnapshot через AtomicReference:
 *    читающие потоки REST API не блокируются во время синхронизации и всегда видят согласованную пару (commit, root).
 */
@ApplicationScoped
public class GitConfigService {

    private final Path localDir;
    private final String repoUrl;
    private final String branch;

    // Атомарная ссылка на актуальный снимок репозитория: безопасное чтение без блокировок на каждом GET-запросе.
    private final AtomicReference<ConfigSnapshot> snapshotRef =
            new AtomicReference<>(ConfigSnapshot.empty());

    public GitConfigService(
            @ConfigProperty(name = "config-server.git.local-dir") String localDir,
            @ConfigProperty(name = "config-server.git.repo-url") String repoUrl,
            @ConfigProperty(name = "config-server.git.branch", defaultValue = "main") String branch) {
        this.localDir = Path.of(localDir);
        this.repoUrl = repoUrl;
        this.branch = branch;
    }

    /**
     * Вызывается один раз при старте приложения.
     * Первичная синхронизация при старте гарантирует, что к моменту приёма трафика конфиги уже загружены.
     */
    void onStart(@Observes StartupEvent event) {
        sync();
    }

    /**
     * Периодическая синхронизация с Git.
     * concurrentExecution = SKIP защищает от наложения задач, если предыдущий git fetch/reset ещё выполняется.
     * synchronized гарантирует, что два потока (например, планировщик и ручной /refresh) не дернут git параллельно.
     */
    @Scheduled(every = "{config-server.git.sync-interval:30s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public synchronized void sync() {
        try {
            ensureRepository();
            // --depth=1 тянет только последний коммит ветки — быстрее и экономит место на диске.
            runGit("fetch", "--depth=1", "origin", branch);
            // Приводим рабочую копию строго к состоянию удалённой ветки, чтобы избежать локальных расхождений.
            runGit("reset", "--hard", "origin/" + branch);
            String commitHash = runGit("rev-parse", "--short", "HEAD").trim();

            // Публикуем новый снимок атомарно после успешного обновления репозитория.
            snapshotRef.set(new ConfigSnapshot(commitHash, localDir));
        } catch (Exception e) {
            throw new IllegalStateException("Git config sync failed", e);
        }
    }

    /**
     * Собирает итоговый словарь свойств для сервиса (application) и профиля (profile).
     * Порядок файлов задаёт приоритет: последующие файлы перезаписывают ключи из предыдущих.
     */
    public ConfigResponse resolve(String application, String profile) {
        ConfigSnapshot snap = snapshotRef.get();
        // LinkedHashMap сохраняет порядок ключей и удобно читается при сериализации в JSON.
        Map<String, String> merged = new LinkedHashMap<>();

        List<Path> candidates = List.of(
                snap.root().resolve("application.properties"),
                snap.root().resolve("application-" + profile + ".properties"),
                snap.root().resolve(application).resolve(application + ".properties"),
                snap.root().resolve(application).resolve(application + "-" + profile + ".properties"),

                snap.root().resolve("application.yml"),
                snap.root().resolve("application-" + profile + ".yml"),
                snap.root().resolve(application).resolve(application + ".yml"),
                snap.root().resolve(application).resolve(application + "-" + profile + ".yml"),

                snap.root().resolve("application.yaml"),
                snap.root().resolve("application-" + profile + ".yaml"),
                snap.root().resolve(application).resolve(application + ".yaml"),
                snap.root().resolve(application).resolve(application + "-" + profile + ".yaml")
        );

        for (Path file : candidates) {
            if (Files.isRegularFile(file)) {
                loadConfigFile(file, merged);
            }
        }

        resolvePlaceholders(merged);

        return new ConfigResponse(application, profile, snap.commit(), merged);
    }

    /**
     * Клонирует репозиторий при первом запуске, если в localDir ещё нет каталога .git.
     */
    private void ensureRepository() throws IOException, InterruptedException {
        if (!Files.isDirectory(localDir.resolve(".git"))) {
            if (localDir.getParent() != null) {
                Files.createDirectories(localDir.getParent());
            }
            runGit("clone", "--branch", branch, "--single-branch", "--depth=1", repoUrl, localDir.toString());
        }
    }

    private void loadConfigFile(Path file, Map<String, String> target) {
        String name = file.getFileName().toString();
        if (name.endsWith(".yml") || name.endsWith(".yaml")) {
            loadYaml(file, target);
        } else {
            loadProperties(file, target);
        }
    }

    /**
     * Загружает один .properties файл и накладывает его пары ключ-значение поверх целевой карты.
     */
    private void loadProperties(Path file, Map<String, String> target) {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
            for (String name : props.stringPropertyNames()) {
                target.put(name, props.getProperty(name));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read properties file: " + file, e);
        }
    }

    private void loadYaml(Path file, Map<String, String> target) {
        Yaml yaml = new Yaml();
        try (InputStream in = Files.newInputStream(file)) {
            Object loaded = yaml.load(in);
            if (loaded instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> tree = (Map<String, Object>) loaded;
                flattenYaml(tree, "", target);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read YAML file: " + file, e);
        }
    }

    private void flattenYaml(Map<String, Object> map, String prefix, Map<String, String> target) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (entry.getKey() == null) continue;
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> nested = (Map<String, Object>) value;
                flattenYaml(nested, key, target);
            } else if (value instanceof List<?> list) {
                for (int i = 0; i < list.size(); i++) {
                    Object item = list.get(i);
                    if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> itemMap = (Map<String, Object>) item;
                        flattenYaml(itemMap, key + "[" + i + "]", target);
                    } else if (item != null) {
                        target.put(key + "[" + i + "]", item.toString());
                    }
                }
            } else if (value != null) {
                target.put(key, value.toString());
            }
        }
    }

    private void resolvePlaceholders(Map<String, String> properties) {
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            String value = entry.getValue();
            if (value != null && value.contains("${")) {
                entry.setValue(resolveValue(value, properties));
            }
        }
    }

    private String resolveValue(String value, Map<String, String> properties) {
        StringBuilder result = new StringBuilder();
        int i = 0;
        while (i < value.length()) {
            int start = value.indexOf("${", i);
            if (start == -1) {
                result.append(value, i, value.length());
                break;
            }
            int end = value.indexOf("}", start);
            if (end == -1) {
                result.append(value, i, value.length());
                break;
            }

            result.append(value, i, start);

            String placeholder = value.substring(start + 2, end);
            String resolved = resolveSinglePlaceholder(placeholder, properties);
            if (resolved == null) {
                result.append("${").append(placeholder).append("}");
            } else {
                result.append(resolved);
            }

            i = end + 1;
        }
        return result.toString();
    }

    private String resolveSinglePlaceholder(String placeholder, Map<String, String> properties) {
        String defaultValue = null;
        String key = placeholder;

        int colonIndex = placeholder.indexOf(':');
        if (colonIndex != -1) {
            key = placeholder.substring(0, colonIndex);
            defaultValue = placeholder.substring(colonIndex + 1);
        }

        String replacement = properties.get(key);
        if (replacement != null && replacement.contains("${")) {
            replacement = resolveValue(replacement, properties);
        }

        return replacement != null ? replacement : defaultValue;
    }
    /**
     * Запускает системную утилиту git через ProcessBuilder.
     * Для Native Image такой подход часто проще JGit: не тянет лишнюю рефлексию и опирается на бинарник git в окружении.
     */
    private String runGit(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));

        ProcessBuilder pb = new ProcessBuilder(command);
        // Если репозиторий уже склонирован, выполняем git-команды внутри его директории.
        if (Files.isDirectory(localDir.resolve(".git"))) {
            pb.directory(localDir.toFile());
        }
        // Объединяем stdout и stderr, чтобы при ошибке увидеть полный текст сообщения от git.
        pb.redirectErrorStream(true);

        Process process = pb.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IOException("git command failed (" + exitCode + "): " + output);
        }
        return output;
    }

    /**
     * Неизменяемый снимок состояния локального репозитория на момент конкретного коммита.
     */
    public record ConfigSnapshot(String commit, Path root) {
        static ConfigSnapshot empty() {
            // System.getProperty("java.io.tmpdir") работает одинаково на Windows и в Linux-контейнерах.
            return new ConfigSnapshot("none", Path.of(System.getProperty("java.io.tmpdir"), "empty-config"));
        }
    }


}