# Kiosco P1S

App Android que convierte un móvil (p. ej. **Oppo A78**, Android ≥ 8) en una pantalla
de control tipo kiosco para una impresora **Bambu Lab P1S**, con funciones inspiradas
en la P2S.

> **Estado: v0.1 — base funcional.** El núcleo (kiosco + rotación + conexión MQTT +
> órdenes + configuración + interfaz) está cableado. La cámara propietaria de la P1S,
> el FTPS, la vigilancia IA, la detección por cámara y el laminado van implementados
> como módulos **pendientes de probar contra la impresora real**. Ver «Hoja de ruta».

---

## Cómo obtener el APK

No hace falta PC con Android Studio para compilar. Dos vías:

### A) En la nube con GitHub Actions (recomendada, gratis)
1. Sube esta carpeta a un repositorio de GitHub (rama `main`).
2. Ve a la pestaña **Actions** → workflow **Build APK** → se ejecuta solo (o pulsa *Run workflow*).
3. Al terminar, descarga el artefacto **kiosco-p1s-debug-apk** → dentro está `app-debug.apk`.
4. Pásalo al móvil e instálalo (activa «Orígenes desconocidos»).

### B) En tu PC con Android Studio
1. Abre la carpeta en Android Studio (Giraffe o superior).
2. Deja que sincronice Gradle y pulsa **Run** o **Build → Build APK(s)**.

---

## Primer arranque (configuración)

1. En la P1S: pantalla → ajustes → **LAN Only Mode** y, debajo, **Developer Mode** (ON).
   Apunta la **IP**, el **número de serie** y el **código de acceso** que muestra.
2. En la app → pestaña **Ajustes** → mete IP, serie y código → **Guardar y conectar**.
3. (Opcional) Cámara externa (RTSP/MJPEG), servidor de laminado, orientación, presencia.

> Con el firmware actual de la P1S, el control local exige LAN Only + Developer Mode,
> lo que desactiva la nube de Bambu y Bambu Handy mientras esté activo.

---

## Arquitectura

```
WebView (assets/web)  ── interfaz del kiosco (HTML/JS, reutiliza el diseño del mockup)
   │  window.Native (puente)
   ▼
WebBridge.kt          ── recibe las llamadas de la UI
   ├─ BambuMqtt.kt     ── control de la impresora (MQTT/TLS 8883, user bblp + código)
   ├─ FtpUploader.kt   ── subir ficheros laminados (FTPS 990)
   ├─ CameraClient.kt  ── cámara interna P1S (TCP 6000, ~1 img/s)  [a probar]
   ├─ SlicerClient.kt  ── laminado vía servidor local (PC con Orca/Cura) [a probar]
   └─ PresenceManager  ── encender pantalla por proximidad/acelerómetro
MainActivity.kt       ── kiosco a pantalla completa, rotación (giroscopio), presencia
```

Interfaz: `assets/web/` → `index.html`, `styles.css`, `app.js`, `viewer.js`
(este último es el **visor del modelo 3D** estilo P2S: dibuja el G-code por capas y
resalta lo ya impreso).

---

## Funciones

| Función | Estado |
|---|---|
| Kiosco a pantalla completa, botón atrás bloqueado | ✅ |
| Rotación: auto (giroscopio) / fija vertical / fija apaisada | ✅ |
| Conexión MQTT (estado, temperaturas, progreso, capa) | ✅ (a validar con impresora) |
| Órdenes: pausar/reanudar/parar, luz, mover ejes, temperaturas | ✅ (a validar) |
| Selector Nube / LAN | ✅ (interfaz; la nube requiere login Bambu — pendiente) |
| Pestaña **Modelo 3D** (vista P2S, avance por capas) | ✅ (demo + carga de G-code) |
| AMS (bandejas y colores) | ✅ |
| Archivos: imprimir laminados | ✅ orden / ⚠️ subida FTPS a probar |
| Cámara P1S (~1 img/s) y cámara externa RTSP/MJPEG | ⚠️ a probar |
| Encendido por presencia (proximidad/acelerómetro) | ✅ / cámara frontal ⬜ |
| Vigilancia IA de fallos (visión local) | ⬜ fase final |
| Módulo de laminado (servidor local) | ⚠️ cliente listo / integración a probar |

---

## Hoja de ruta

1. Validar MQTT/FTPS/cámara contra tu P1S y afinar payloads.
2. Carga real del G-code en el visor 3D al imprimir.
3. Vigilancia IA (modelo TFLite) + detección de presencia por cámara frontal.
4. Laminado: endpoint del servidor local (Orca/Cura) y, más adelante, CuraEngine embebido.
5. Modo nube (login con cuenta Bambu) para el selector Nube/LAN.

## Avisos

- La verificación del certificado TLS está relajada (cert autofirmado de la P1S);
  mejora pendiente: fijar la huella tras la primera conexión.
- Pantalla AMOLED 24/7: usa tema oscuro (ya aplicado), brillo bajo y límite de carga.
