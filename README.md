# config-server

Сервер централизованной конфигурации: клонирует Git-репозиторий с конфигами сервисов,
периодически синхронизирует его и отдаёт плоские свойства через REST.
Умеет разворачивать секреты из Vault KV v2, Vault Transit и Jasypt.

## API

| Метод | Путь | Назначение |
|---|---|---|
| GET | `/api/v1/config/{application}/{profile}` | конфиг сервиса для профиля (`docker`, `dev`, ...) |
| GET | `/api/v1/config/{application}` | конфиг без профиля |
| POST | `/api/v1/config/refresh` | принудительная синхронизация с Git |
| POST | `/api/v1/config/encrypt` | Jasypt: `plain` → `ENC(...)` |
| POST | `/api/v1/config/encrypt/vault` | Vault Transit: `plain` → `vault-transit:vault:v1:...` |
| GET | `/q/health/ready` | readiness: репозиторий синхронизирован |

## Настройки (переменные окружения)

| Переменная | По умолчанию |
|---|---|
| `CONFIG_SERVER_GIT_REPO_URL` | `https://github.com/Gussia835/hub_configurations.git` |
| `CONFIG_SERVER_GIT_BRANCH` | `main` |
| `CONFIG_SERVER_GIT_LOCAL_DIR` | `/tmp/config-repo` |
| `CONFIG_SERVER_GIT_SYNC_INTERVAL` | `30s` |
| `CONFIG_SERVER_SECRETS_MODE` | `all` (`all`/`vault`/`jasypt`/`none`) |
| `CONFIG_SERVER_SECRETS_STRICT` | `false` |
| `CONFIG_SERVER_SECRETS_VAULT_ADDRESS` | `http://127.0.0.1:8200` |
| `VAULT_TOKEN` | — |
| `CONFIG_SERVER_SECRETS_VAULT_TRANSIT_KEY` | `itone-config` |
| `JASYPT_ENCRYPTOR_PASSWORD` | — |

## Docker

`Dockerfile` собирает JVM-вариант (`build/quarkus-app`) на Java 25, ставит `git` и `curl`
и слушает порт `8080`. Пример запуска — в корневом `docker-compose-config.yml`.

This project uses Quarkus, the Supersonic Subatomic Java Framework.

If you want to learn more about Quarkus, please visit its website: <https://quarkus.io/>.

## Running the application in dev mode

You can run your application in dev mode that enables live coding using:

```shell script
./gradlew quarkusDev
```

> **_NOTE:_**  Quarkus now ships with a Dev UI, which is available in dev mode only at <http://localhost:8080/q/dev/>.

## Packaging and running the application

The application can be packaged using:

```shell script
./gradlew build
```

It produces the `quarkus-run.jar` file in the `build/quarkus-app/` directory.
Be aware that it’s not an _über-jar_ as the dependencies are copied into the `build/quarkus-app/lib/` directory.

The application is now runnable using `java -jar build/quarkus-app/quarkus-run.jar`.

If you want to build an _über-jar_, execute the following command:

```shell script
./gradlew build -Dquarkus.package.jar.type=uber-jar
```

The application, packaged as an _über-jar_, is now runnable using `java -jar build/*-runner.jar`.

## Creating a native executable

You can create a native executable using:

```shell script
./gradlew build -Dquarkus.native.enabled=true
```

Or, if you don't have GraalVM installed, you can run the native executable build in a container using:

```shell script
./gradlew build -Dquarkus.native.enabled=true -Dquarkus.native.container-build=true
```

You can then execute your native executable with: `./build/config-server-1.0.0-SNAPSHOT-runner`

If you want to learn more about building native executables, please consult <https://quarkus.io/guides/gradle-tooling>.

## Related Guides

- YAML Configuration ([guide](https://quarkus.io/guides/config-yaml)): Use YAML to configure your Quarkus application

## Provided Code

### YAML Config

Configure your application with YAML

[Related guide section...](https://quarkus.io/guides/config-reference#configuration-examples)

The Quarkus application configuration is located in `src/main/resources/application.yml`.
