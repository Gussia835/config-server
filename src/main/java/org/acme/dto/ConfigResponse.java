package org.acme.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.util.Map;
/**
 * DTO ответа REST API: отдаёт имя приложения, профиль, версию (хэш коммита) и итоговые свойства.
 */
@RegisterForReflection
public record ConfigResponse(
        String application,
        String profile,
        String version,
        Map<String, String> properties
) {}