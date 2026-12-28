# Backend de Pasitos

Servidor Kotlin/JVM con Ktor Netty y PostgreSQL 16. Abrir `backend/` en IntelliJ IDEA.

La especificación oficial está en
[Google Drive](https://drive.google.com/drive/folders/1uXTYhwSPfYaTCs9BrH1HyrU7GV_3y0Y7),
especialmente 01 · Stack y 11 · Backend.

## Requisitos

- JDK 21 y PostgreSQL 16.
- Docker con su motor iniciado para las pruebas de integración con Testcontainers.
- Gradle 9.8.0 se descarga con el wrapper; no hace falta instalarlo.

## Ejecutar en local

Desde `backend/`, copiar `.env.example` como `.env` y completar los datos de una base
PostgreSQL local existente. En PowerShell: `Copy-Item .env.example .env`.
Elegir una contraseña propia y conservar `APP_ENV=local`. Las variables del proceso
tienen prioridad sobre `.env`; en `ci` y `staging` no se carga el archivo.

```sh
./gradlew run
curl http://localhost:8080/health
```

En PowerShell, usar `.\gradlew.bat run` e `Invoke-RestMethod http://localhost:8080/health`.
La respuesta sana es `{"status":"ok","database":"connected"}` con HTTP 200.
Si la base deja de responder, `/health` devuelve HTTP 503. Al iniciar, una conexión o
migración inválida impide levantar el servidor.

`HOST` y `PORT` controlan la escucha HTTP (por defecto `0.0.0.0:8080`).
`DB_HOST`, `DB_NAME`, `DB_USER` y `DB_PASSWORD` son obligatorias; `DB_PORT` vale 5432
por defecto. `APP_ENV` admite solo `local`, `ci` o `staging`.
`JWT_SECRET` es obligatorio: usar una clave aleatoria de al menos 64 caracteres,
guardada fuera del repositorio y estable entre reinicios. Cambiarla invalida los
permisos de acceso emitidos con la clave anterior. `TERMS_VERSION` vale `1` por defecto.
Los servicios de tareas posteriores tienen sus variables indicadas como comentarios en
`.env.example`; todavía no se usan ni se solicitan credenciales para ellos.

## Sesiones (I0-05, #159)

Todas las rutas usan JSON bajo `/api/v1`:

| Método y ruta | Resultado |
| --- | --- |
| `POST /auth/register` | Crea cuenta tutora, registra aceptación de términos y abre sesión (201). |
| `POST /auth/login` | Valida email y contraseña y abre una sesión independiente. |
| `POST /auth/refresh` | Renueva el acceso y reemplaza el token de renovación. |
| `POST /auth/logout` | Cierra la sesión autenticada (204). |
| `GET /me` | Devuelve la cuenta de la sesión autenticada. |

Los contratos están en `shared/api/auth`. El registro exige nombre, apellido, email,
contraseña de al menos 8 caracteres con letra y número, `acceptTerms=true` y la
versión vigente. El email se normaliza; las contraseñas se guardan con bcrypt, costo
12. Para contraseñas de más de 72 bytes se usa la estrategia SHA-512 de la biblioteca
bcrypt; no se descarta el final de la contraseña. La verificación de email se
incorpora en I1-B1 (ver abajo); Google y registro profesional corresponden a otras tareas.

El acceso usa JWT HS256 de 15 minutos con `sub`, `sid` y `jti`, sin datos personales.
Las rutas protegidas exigen `Authorization: Bearer <accessToken>` y comprueban que la
sesión siga activa en PostgreSQL. El token de renovación tiene 256 bits aleatorios;
solo se guarda su hash SHA-256. La sesión vence tras 30 días sin uso: tanto renovar
como usar una ruta autenticada extienden ese plazo. Reutilizar el token inmediatamente
anterior revoca toda esa sesión. Uno más antiguo se rechaza sin revocar la actual.
Cerrar sesión invalida tanto el acceso como la renovación de esa sesión.

Hay dos límites independientes:

- Cinco contraseñas incorrectas consecutivas bloquean la cuenta durante 15 minutos.
  Una contraseña correcta reinicia el contador cuando la cuenta no está bloqueada.
- `AUTH_RATE_LIMIT` vale **10 pedidos por minuto por IP de conexión**, compartidos
  entre las rutas `/auth/*`, sean correctos o incorrectos. Es el valor inicial acordado
  el 22/11/2026 para #159; Drive exige limitar pedidos, pero no define esa cifra.
  No se confía en `X-Forwarded-For` enviado por clientes. Al desplegar detrás de un
  proxy habrá que configurar explícitamente el origen confiable para conservar el
  límite por cliente. `GET /me` permite 120 pedidos por minuto por cuenta.

El exceso de pedidos devuelve 429 con `Retry-After`; una cuenta bloqueada devuelve
423. Los errores usan `ErrorResponse` compartido. Los registros no incluyen cuerpos,
contraseñas, tokens ni datos personales. Este cambio no conecta todavía la pantalla
Android de inicio de sesión.

## Verificación de email y recuperación (I1-B1, #164)

El registro crea la cuenta sin verificar, guarda el consentimiento y envía un
email con versiones HTML y texto. Conserva la sesión inicial definida en
11 · Backend; un nuevo login con contraseña correcta y email sin verificar
responde **403 email_not_verified**, sin abrir otra sesión ni sumar un intento
fallido. La pantalla Android para guiar la verificación corresponde a I1-A1.

| Ruta | Uso |
| --- | --- |
| `POST /api/v1/auth/email-verification` | Reenvía la verificación: cuerpo `{ "email": "..." }`. |
| `POST /api/v1/auth/password-reset` | Pide recuperación con el mismo cuerpo. |
| `GET /web/verify-email?token=...` | Verifica y muestra el resultado. |
| `GET /web/reset-password?token=...` | Muestra el formulario de contraseña nueva. |
| `POST /web/reset-password` | Formulario con `token` y `password`; actualiza y revoca todas las sesiones. |

Los pedidos de email responden el mismo mensaje exista o no la cuenta; tampoco
revelan fallos SMTP. Los errores de transporte se registran sin destinatario,
cuerpo ni enlace. El reenvío permite reintentar si no se recibió el mensaje.
El registro envía después del commit: un fallo SMTP no borra la cuenta creada;
se puede pedir otro enlace por la ruta de reenvío.

Los tokens tienen 256 bits aleatorios y solo se guarda SHA-256 en la tabla
`email_tokens` existente, sin una migración nueva. Verificación vence a las 24
horas; recuperación a los 60 minutos. La recuperación invalida todos los enlaces
de recuperación anteriores de esa cuenta, además de las sesiones. Consumir un
enlace se confirma junto con su acción, bajo bloqueo de cuenta y token para
evitar dos consumos simultáneos. Un enlace inválido, vencido o usado muestra un
formulario para pedir otro. El bloqueo temporal de login no impide recuperar.

Las páginas Thymeleaf no usan cookies de sesión; el token de un uso autoriza
el cambio. No incluyen recursos de terceros y usan `no-store`, `no-referrer`,
CSP y formularios sin contraseña precargada. Web y API comparten el límite de
pedidos de autenticación. Los logs omiten query strings y cuerpos.

En local, levantar Mailpit con Docker y configurar `SMTP_HOST=localhost`,
`SMTP_PORT=1025`, `MAIL_FROM=pasitos@localhost.test` y
`PUBLIC_BASE_URL=http://localhost:8080`. Los correos se ven en
<http://localhost:8025>; Mailpit no los envía a destinatarios reales. Compose
configura el host interno `mailpit` y permite cambiar el remitente y la URL
pública (si se publica otro puerto, ajustar también esa URL).

En staging son obligatorias `SMTP_HOST`, `SMTP_PORT`, `MAIL_FROM` y
`PUBLIC_BASE_URL` con HTTPS. `SMTP_USER` y `SMTP_PASSWORD` se configuran juntos
cuando el proveedor exige autenticación; el envío exige STARTTLS y verifica
certificados. La URL de los enlaces se construye desde esa configuración,
sin confiar en el Host recibido del navegador. El proveedor y el dominio real
corresponden a T-10/T-11; no se contratan ni configuran desde esta tarea.

## Sincronización genérica (I0-08, #162)

Las tres rutas requieren la sesión JWT vigente y comparten el límite de 120
pedidos por minuto por cuenta con `/me`:

| Ruta bajo `/api/v1` | Resultado |
| --- | --- |
| `GET /sync/changes?cursor=0` | Cambios posteriores al cursor, hasta 500 filas entre todas las colecciones, `hasMore`, cursor siguiente y avisos de acceso. |
| `GET /sync/snapshot/{childId}` | Todas las filas vigentes disponibles de un niño autorizado. Sin acceso devuelve 404. |
| `POST /sync/push` | Procesa `mutations` en orden; cada una confirma o revierte su propia transacción y devuelve APPLIED o REJECTED con código y regla. |

Los contratos están en `shared/api/sync`. En producción el registro de
`Dependencies.kt` está **vacío**, según ADR-28: I0 prepara el mecanismo y cada
dominio de I1 conectará su `SyncEntity`. Las entidades de las pruebas son ficticias
y nunca se registran en la aplicación. Por eso estas rutas todavía no publican ni
modifican mediciones, hábitos u otros datos reales.

El alcance actual comprende los niños con tutoría activa de la cuenta, excluyendo
niños borrados. `patients` acepta como máximo 50 UUID, pero no amplía ese alcance:
los vínculos y permisos pediátricos corresponden a I3. `newChildIds` permite pedir
una foto completa al recibir acceso a datos anteriores al cursor.
`revokedChildIds` se consulta por cuenta, aunque la tutoría ya no exista. El cliente
debe purgar primero los accesos revocados y luego descargar las nuevas fotos.

Cada implementación de `SyncEntity` debe:

- Devolver cambios ordenados por versión, respetando alcance y límite, incluidos
  los borrados como `deleted:true`. La foto completa excluye filas borradas.
- Usar `Caller` para aplicar autoría, permisos y privacidad también en lecturas.
- Validar todas las reglas del dominio en `apply`. Solo MEASUREMENT, HABIT, EVENT
  y MILESTONE_ACHIEVEMENT admiten escritura por esta vía; los demás usan sus rutas
  de dominio cuando se implementen.
- Hacer UPSERT por UUID sin duplicar ni cambiar la versión al repetir los mismos
  datos; DELETE repetido es APPLIED y una fila borrada no puede resucitar.
- Rechazar con `SyncRejection(code, message, rule)` y mensajes sin datos personales.
  La excepción revierte la mutación, sin revertir las anteriores del lote.

La migración nueva instala `set_sync_version()` en las cinco tablas sincronizables
de la base y en `access_revocations`, conservando las versiones existentes. Cada
tabla sincronizable nueva deberá instalar el mismo trigger. El servicio que quite
una tutoría deberá llamar `SyncRepository.recordRevocation` en esa misma transacción;
esta tarea no agrega todavía la operación de quitar tutores.

Las versiones usan una secuencia global. Para que un cursor no saltee escrituras
pendientes, los escritores toman el bloqueo asesor transaccional `(162, 1)` antes
de asignar una versión; las lecturas toman su variante compartida con aislamiento
READ COMMITTED. Los servicios de dominio deberán tomar `lockForWrite()` antes de
bloquear o modificar filas sincronizables. Es una coordinación global adecuada al
volumen inicial: las lecturas pueden compartirla, pero las escrituras se serializan.
Los manejadores deben mantener estas transacciones breves, sin llamadas de red.

## Pruebas

```sh
./gradlew test
```

En PowerShell: `.\gradlew.bat test`. Testcontainers crea un PostgreSQL 16 temporal, aislado
de la base local, y lo elimina al terminar. La suite falla si Docker no está disponible;
no omite las pruebas de integración ni usa una base en memoria.
Los informes quedan en `build/reports/tests/test/index.html`.

## Organización

`Application.kt` construye las dependencias a mano y registra las rutas.
`common/` contiene configuración, conexión, errores y logs; `health/` contiene el estado
del servicio. Los dominios nuevos van en paquetes en inglés con `XRoutes`, `XService`,
`XRepository` y `XTables`, sin reglas de negocio en las rutas ni en los repositorios.

Flyway ejecuta las migraciones de `src/main/resources/db/migration` con `outOfOrder=true`
y limpieza deshabilitada. El esquema de dominio corresponde a #158 (I0-11); #159 usa
sus tablas de cuentas, consentimientos y sesiones sin modificar la migración publicada.
`ErrorResponse` y los contratos de autenticación viven en `shared/api`.
