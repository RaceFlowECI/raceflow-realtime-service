# RaceFlow · Realtime Service

> ⚠️ Estado: ***FINALIZADO*** Versión académica

[![Build](https://github.com/RaceFlowECI/raceflow-realtime-service/actions/workflows/build.yml/badge.svg)](https://github.com/RaceFlowECI/raceflow-realtime-service/actions/workflows/build.yml)

Recibe posiciones GPS por WebSocket y calcula el ranking en vivo de cada sala.

> [!NOTE]
> Hace parte de **RaceFlow**. La descripción general, la arquitectura y los autores están en el [perfil de la organización](https://github.com/RaceFlowECI).

## Qué hace

- Crea salas con un código, deja que otros atletas se unan y devuelve el estado de cada sala por REST.
- Mantiene un WebSocket por atleta: recibe sus posiciones GPS, recalcula el ranking de la sala y se lo envía a todos los participantes.
- Retransmite reacciones y la señalización del chat de voz entre navegadores (WebRTC P2P).
- Gestiona invitaciones a salas.
- Consulta por gRPC el perfil del atleta en `raceflow-auth-service`, en vez de confiar en el nombre que manda el cliente.
- Guarda cada ranking en Redis como caché y publica en RabbitMQ un evento cuando se crea una sala.

## Tecnologías

![Java](https://img.shields.io/badge/Java-ED8B00?style=flat-square&logo=openjdk&logoColor=white) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-6DB33F?style=flat-square&logo=springboot&logoColor=white) ![WebSocket](https://img.shields.io/badge/WebSocket-010101?style=flat-square&logo=socketdotio&logoColor=white) ![gRPC](https://img.shields.io/badge/gRPC-244C5A?style=flat-square) ![Redis](https://img.shields.io/badge/Redis-DC382D?style=flat-square&logo=redis&logoColor=white) ![RabbitMQ](https://img.shields.io/badge/RabbitMQ-FF6600?style=flat-square&logo=rabbitmq&logoColor=white) ![Maven](https://img.shields.io/badge/Maven-C71A36?style=flat-square&logo=apachemaven&logoColor=white) ![Docker](https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white)

## Requisitos

- Java 21 (JDK) y Maven 3.9.
- Redis y RabbitMQ corriendo en local (por ejemplo, con Docker).

> [!IMPORTANT]
> Primero levanta [`raceflow-auth-service`](https://github.com/RaceFlowECI/raceflow-auth-service): este servicio le consulta el perfil de cada atleta por gRPC en el puerto 9090.

## Configuración

Salvo `JWT_SECRET`, todas las variables tienen un valor por defecto para desarrollo local en [`application.yml`](src/main/resources/application.yml).

| Variable | Para qué sirve |
|---|---|
| `SPRING_REDIS_HOST`, `SPRING_REDIS_PORT`, `SPRING_REDIS_PASSWORD`, `SPRING_REDIS_SSL` | Conexión a Redis |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` | Conexión a RabbitMQ |
| `JWT_SECRET` | **Obligatoria, sin valor por defecto.** Secreto con el que se validan los JWT; debe ser el mismo de `raceflow-auth-service` |
| `AUTH_GRPC_HOST`, `AUTH_GRPC_PORT` | Dónde está el servidor gRPC de `raceflow-auth-service` |
| `OTEL_*` | Envío de trazas a Tempo; están en [`.env.example`](.env.example) |

> [!CAUTION]
> Los valores por defecto de `application.yml` son solo para desarrollo. En cualquier despliegue, define las contraseñas como variables de entorno y nunca subas un archivo `.env`.

## Ejecución

```bash
git clone https://github.com/RaceFlowECI/raceflow-realtime-service.git
cd raceflow-realtime-service
export JWT_SECRET=<la-misma-clave-que-usa-raceflow-auth-service>
mvn spring-boot:run
```

Spring Boot no lee el archivo `.env`: la variable se define en la terminal (en PowerShell, `$env:JWT_SECRET="..."`). El servicio queda en `http://localhost:8083`.

Con Docker:

```bash
docker build -t raceflow-realtime-service .
docker run -p 8083:8083 -e JWT_SECRET=<clave> raceflow-realtime-service
```

La imagen incluye el agente de OpenTelemetry; con `mvn spring-boot:run` no se envían trazas.

## Cómo se usa

### REST

Todas las rutas piden el encabezado `Authorization: Bearer <jwt>`.

| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `POST /rooms/create` | `{"name": "..."}` | 201 con `roomCode` y `createdBy` |
| `POST /rooms/join` | `{"roomCode": "...", "name": "..."}` | 200 con `roomCode` y `athleteCount` |
| `GET /rooms/{roomCode}/state` | | 200 con los atletas de la sala y sus posiciones; 403 si quien pregunta no está en la sala |
| `POST /rooms/{roomCode}/invite` | `{"email": "..."}` | 201: invita a ese atleta a la sala |
| `GET /invitations` | | 200 con las invitaciones pendientes del usuario |
| `DELETE /invitations/{roomCode}` | | 204: descarta la invitación a esa sala |

El nombre que manda el cliente se reemplaza por el del perfil que devuelve `raceflow-auth-service` por gRPC.

### WebSocket

```
ws://localhost:8083/ws/room/{roomCode}?token={jwt}
```

El JWT va como parámetro porque el navegador no deja enviar encabezados al abrir un WebSocket. Sin token válido, la conexión se rechaza con 401; si el atleta no ha creado la sala ni se ha unido a ella, con 403.

| Mensaje del cliente (`type`) | Qué hace |
|---|---|
| `POSITION` | Envía la posición del atleta (`latitude`, `longitude`); se descarta si falta una coordenada o está fuera de rango |
| `REACTION` | Envía una reacción a la sala |
| `VOICE_JOIN`, `VOICE_LEAVE`, `VOICE_OFFER`, `VOICE_ANSWER`, `VOICE_ICE` | Señalización del chat de voz WebRTC |

```json
{ "type": "POSITION", "latitude": 4.7110, "longitude": -74.0721 }
```

| Mensaje del servidor (`type`) | Qué contiene |
|---|---|
| `ROOM_STATE` | `roomCode`, `timestamp` y el `ranking`: por atleta, puesto, nombre, posición, distancia en km y si está conectado |
| `REACTION` | La reacción enviada por otro atleta |
| `VOICE_PEER_JOINED`, `VOICE_PEER_LEFT` | Quién entra o sale del chat de voz |

## Arquitectura

```mermaid
flowchart LR
    FE[raceflow-frontend] -->|WebSocket /ws/room| WS[RoomWebSocketHandler]
    GW[raceflow-api-gateway] -->|/rooms| REST[RoomRestController]
    WS --> RM[RoomManager]
    REST --> RM
    RM --> RK[RankingService]
    RK --> ST[RankingStrategy]
    RK --> RD[(Redis: caché del ranking)]
    RM -->|gRPC| AU[raceflow-auth-service]
    RM -->|room.activated| MQ{{RabbitMQ}}
```

El ranking se calcula con una estrategia intercambiable (`RankingStrategy`). Hoy hay una sola, `DistanceRankingStrategy`: primero los atletas conectados, luego por mayor distancia recorrida.

**Decisiones clave:**
- **El WebSocket no pasa por el gateway:** proxiarlo añade una capa reactiva que no aporta al alcance del proyecto.
- **Redis es una caché de mejor esfuerzo:** si falla, se registra y el tiempo real sigue funcionando.

## Estructura del proyecto

```
📦 raceflow-realtime-service
 ┣ 📂 .github/workflows/
 ┃ ┗ ⚙️ build.yml                       # Compila, prueba con JaCoCo, analiza con SonarCloud y despliega en Azure
 ┣ 📂 src/main/java/edu/eci/arsw/raceflow/realtime/
 ┃ ┣ 📂 config/                         # RabbitMQ, Redis, seguridad y registro del WebSocket
 ┃ ┣ 📂 controller/                     # REST de salas e invitaciones
 ┃ ┣ 📂 dto/                            # Mensajes y respuestas
 ┃ ┣ 📂 exception/                      # Manejo de errores
 ┃ ┣ 📂 grpc/                           # Cliente gRPC hacia raceflow-auth-service
 ┃ ┣ 📂 messaging/                      # Publicación de eventos de sala en RabbitMQ
 ┃ ┣ 📂 metrics/                        # Métricas de negocio con Micrometer
 ┃ ┣ 📂 model/                          # Estado de la sala, del atleta y del ranking
 ┃ ┣ 📂 service/                        # Salas, ranking, invitaciones y JWT
 ┃ ┣ 📂 simulation/                     # Simulación de incidentes; solo existe con el perfil lab
 ┃ ┣ 📂 strategy/                       # Estrategias de ranking
 ┃ ┣ 📂 websocket/                      # Handler del WebSocket y autenticación del handshake
 ┃ ┗ 📜 RealtimeApplication.java        # Punto de entrada
 ┣ 📂 src/main/proto/
 ┃ ┗ 📜 user_profile.proto              # Contrato gRPC del perfil de usuario
 ┣ 📂 src/main/resources/
 ┃ ┣ ⚙️ application.yml                 # Configuración y valores por defecto
 ┃ ┗ ⚙️ logback-spring.xml              # Logs en JSON
 ┣ 📂 src/test/                         # 85 pruebas
 ┣ ⚙️ .env.example                      # Variables de OpenTelemetry
 ┣ ⚙️ Dockerfile                        # Imagen con el agente de OpenTelemetry
 ┣ ⚙️ pom.xml                           # Dependencias, gRPC y JaCoCo (85 %)
 ┗ 📄 README.md                         # Este archivo
```

## Mensajería

| Publica | Consume |
|---|---|
| `room.activated` en el exchange `raceflow.events`, al crear una sala (lo consume `raceflow-metrics-service`) | Nada |

## Observabilidad

Los endpoints de `simulation/` (`/api/simulate/...`) solo existen con `SPRING_PROFILES_ACTIVE=lab`, porque no piden autenticación.


| Qué | Dónde |
|---|---|
| Salud | `http://localhost:8083/actuator/health` |
| Métricas | `http://localhost:8083/actuator/prometheus`: posiciones recibidas y rechazadas, actualizaciones de ranking y su duración, escrituras en Redis, reacciones y conexiones WebSocket activas (`raceflow_*`) |
| Logs y trazas | Logs en JSON hacia Loki y trazas hacia Tempo, consultables en Grafana desde [`raceflow-observability`](https://github.com/RaceFlowECI/raceflow-observability) |

## Pruebas

```bash
export JWT_SECRET=solo-para-pruebas
mvn test
```

Resultado esperado: `Tests run: 85, Failures: 0, Errors: 0, Skipped: 0` y `BUILD SUCCESS`. Las pruebas no necesitan Redis, RabbitMQ ni `raceflow-auth-service`.

`mvn verify` además exige 85 % de cobertura con JaCoCo; el reporte queda en `target/site/jacoco/index.html`.

## Despliegue

Cada push a `main` compila, prueba, pasa por SonarCloud y despliega en Azure App Service (`raceflow-realtime-svc`), según [`build.yml`](.github/workflows/build.yml).

> [!NOTE]
> El despliegue ya no está activo. Última verificación: 2026-12-15.

## Estado y limitaciones conocidas

Estado: finalizado en 2026-1; no se mantiene.

- Las salas viven en la memoria de cada instancia; Redis solo guarda una copia del ranking. Con varias réplicas, cada una ve solo sus propias salas.
- Hay una sola estrategia de ranking (por distancia); el deporte de la sala no cambia el cálculo.
- `.env.example` solo trae las variables de OpenTelemetry; las demás están documentadas arriba.
- Sin `JWT_SECRET` definida, 3 pruebas de `SimulationProfileTest` fallan al cargar el contexto: a diferencia de `RealtimeApplicationTests`, no fijan `jwt.secret`. Mientras se corrige, corre las pruebas con la variable definida.
