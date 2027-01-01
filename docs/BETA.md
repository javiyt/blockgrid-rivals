# BlockGrid Rivals · Beta privada instalable (T28)

**Versión:** 0.1.0-beta01  
**Variante:** beta (`dev.javiyt.blockgridrivals.beta`)  
**Milestone:** M5 · Beta local  
**Fecha:** 2026-12-31

## Resumen

Variante instalable para prueba local con datos aislados del build de desarrollo. Permite verificar el journey de actualización con preservación de datos (récord, bandeja, mapa de niveles y sellos) usando `adb install -r`.

## Características de la variante beta

- **applicationId:** `dev.javiyt.blockgridrivals.beta` (sufijo `.beta` separa el espacio de datos del build debug)
- **versionName:** `0.1.0-beta01`
- **versionCode:** 1 (inicial; override disponible vía `-Pblockgrid.versionCode=N` para testing de actualización)
- **isDebuggable:** false
- **isMinifyEnabled:** false
- **Firma:** condicional — usa `keystore.properties` si existe, sino produce APK sin firmar

## Requisitos previos

1. **JDK 21** (OpenJDK; probado con 21.0.13)
2. **Android SDK** (android-37.1, build-tools 36.0.0)
3. **Clave de test local** fuera de Git (ver sección «Creación de la clave de test»)

## Creación de la clave de test

**Importante:** La clave de test debe crearse **fuera del repositorio** y mantenerse estable entre builds para permitir el journey de actualización. Nunca generar ni usar claves de producción (AC-3 y política de seguridad).

### Opción 1: Crear nueva clave de test (recomendado para primera vez)

```bash
# Crear directorio fuera del repo
mkdir -p "$HOME/.blockgrid"

# Generar clave de test (RSA 2048, validez 10000 días ≈ 27 años)
keytool -genkeypair -v \
  -keystore "$HOME/.blockgrid/beta-test.jks" \
  -alias beta-test \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -storepass beta-test-password \
  -keypass beta-test-password \
  -dname "CN=BlockGrid Beta Test, OU=Testing, O=Local, L=Local, C=ES"

# Verificar que la clave se creó correctamente
keytool -list -v -keystore "$HOME/.blockgrid/beta-test.jks" -storepass beta-test-password
```

### Opción 2: Usar clave existente

Si ya tienes una clave de test en otra ubicación, ajusta la ruta en `keystore.properties`.

## Configuración de firma (opcional)

Para firmar la variante beta, crea el archivo `keystore.properties` en la raíz del repositorio (este archivo está en `.gitignore` y nunca se versiona):

```properties
# keystore.properties (NO versionar)
storeFile=/Users/TU_USUARIO/.blockgrid/beta-test.jks
storePassword=beta-test-password
keyAlias=beta-test
keyPassword=beta-test-password
```

**Nota:** Si `keystore.properties` no existe, `assembleBeta` producirá un APK sin firmar (`app-beta-unsigned.apk`). Esto es válido para testing local pero no permite el journey de actualización (que requiere la misma firma entre builds).

## Construcción del APK beta

### Sin firma (APK unsigned)

```bash
./gradlew :app:assembleBeta
```

El APK se genera en: `app/build/outputs/apk/beta/app-beta-unsigned.apk`

### Con firma (APK firmado)

```bash
./gradlew :app:assembleBeta
```

El APK se genera en: `app/build/outputs/apk/beta/app-beta.apk`

### Con versionCode personalizado (para testing de actualización)

```bash
./gradlew :app:assembleBeta -Pblockgrid.versionCode=2
```

## Ubicación del APK y huella SHA-256

### APK sin firmar

```bash
shasum -a 256 app/build/outputs/apk/beta/app-beta-unsigned.apk
```

### APK firmado

```bash
shasum -a 256 app/build/outputs/apk/beta/app-beta.apk
```

**Registrar la huella SHA-256 en la entrega** (AC-3: trazabilidad de la entrega).

## Instalación y actualización

### Instalación limpia

```bash
# Con dispositivo conectado
adb install app/build/outputs/apk/beta/app-beta.apk

# O vía Gradle (instala la variante debug por defecto)
./gradlew :app:installBeta
```

### Actualización sobre build anterior (journey AC-1)

El journey de actualización requiere:
1. **Misma firma** (misma clave de test)
2. **Mismo applicationId** (`dev.javiyt.blockgridrivals.beta`)
3. **versionCode mayor o igual** (para `adb install -r`)

```bash
# 1. Instalar build de ensayo (rehearsal)
adb install app/build/outputs/apk/beta/app-beta.apk

# 2. Jugar en modo avión (generar datos: récord, progreso, sellos)
adb shell svc wifi disable
adb shell svc data disable
# ... jugar manualmente ...

# 3. Cerrar la app
adb shell am kill dev.javiyt.blockgridrivals.beta

# 4. Reanudar (verificar que los datos persisten)
adb shell monkey -p dev.javiyt.blockgridrivals.beta -c android.intent.category.LAUNCHER 1

# 5. Actualizar sobre el build anterior
adb install -r app/build/outputs/apk/beta/app-beta.apk

# 6. Verificar preservación: récord, bandeja, mapa de niveles y sellos
# ... abrir app y verificar manualmente ...

# 7. Restaurar conectividad
adb shell svc wifi enable
adb shell svc data enable
```

**Evidencia requerida (AC-1):** Documentar antes/después con capturas o logs que muestren la preservación de datos.

## Changelog

### 0.1.0-beta01 (2026-12-31)

**Variante beta inicial para T28**

- ✅ Variante `beta` con `applicationIdSuffix = ".beta"`
- ✅ `versionName = "0.1.0-beta01"`, `versionCode = 1` (inicial)
- ✅ Firma condicional vía `keystore.properties` (fuente fuera de Git)
- ✅ Override de `versionCode` vía `-Pblockgrid.versionCode=N` para testing de actualización
- ✅ Datos aislados del build debug (applicationId diferente)
- ✅ Documentación de build, instalación y journey de actualización

**Dependencias integradas:**
- T26 (balance): `docs/BALANCE.md`, `scripts/balance.sh`
- T27 (rendimiento): `docs/performance.md`, `scripts/perf.sh`, `isProfileable = true` en release

**Fuera de alcance (T28):**
- ❌ Publicar release en Google Play
- ❌ Mergear o cerrar el issue
- ❌ Distribuir el APK externamente
- ❌ Claves de producción

## Limitaciones conocidas

1. **Journey de actualización requiere dispositivo/emulador:** AC-1 exige un journey real con `adb install -r`. Si no hay dispositivo disponible, el punto queda **pendiente documentado** (permitido por AC-2).

2. **Clave de test debe estar presente:** Si `keystore.properties` o la clave de test no existen en la máquina, `assembleBeta` produce APK sin firmar. El journey de actualización no es ejecutable en ese caso (punto pendiente documentado).

3. **Datos aislados por diseño:** El sufijo `.beta` separa el espacio de datos beta del debug. La preservación entre actualizaciones depende solo de **misma firma + mismo applicationId** (no hay backup automático: `allowBackup="false"`).

4. **No hay tests automáticos del journey de actualización:** La actualización entre dos APKs no es automatizable en una sola ejecución de `connectedDebugAndroidTest`. Los journeys automáticos existentes (`PersistenceJourneyTest`, `RewardsJourneyTest`, `RecreationJourneyTest`) son los análogos verificables de la preservación de datos.

5. **CI no construye la variante beta:** `scripts/check.sh` y los workflows de GitHub Actions no incluyen `:app:assembleBeta`. La variante beta es solo para testing local y no se publica (out of scope).

## Checklist de decisión beta (AC-3)

### Evidencia requerida

- [ ] **Commit:** Identificar el commit de la entrega (`git rev-parse HEAD`)
- [ ] **Versión:** `versionName = "0.1.0-beta01"`, `versionCode = 1` (o el override usado)
- [ ] **Variante:** `beta` (`dev.javiyt.blockgridrivals.beta`)
- [ ] **Huella SHA-256:** `shasum -a 256 app/build/outputs/apk/beta/app-beta.apk`
- [ ] **Dispositivo probado:** Modelo, API y emulador/dispositivo físico (si AC-1 se ejecutó)
- [ ] **Fallos abiertos:** Listar cualquier fallo conocido o pendiente

### Verificaciones completadas

- [ ] `./scripts/check.sh` pasa (exit 0)
- [ ] `./gradlew --no-daemon :app:connectedDebugAndroidTest` pasa o queda pendiente documentado
- [ ] `python3 content/validate_levels.py` pasa
- [ ] `./gradlew :app:assembleBeta` produce APK (firmado o unsigned)
- [ ] `git status --porcelain` limpio (binarios, credenciales y claves **no** versionados)
- [ ] Revisión del manifiesto fusionado beta: `app/build/intermediates/merged_manifests/beta/AndroidManifest.xml` (sin permisos innecesarios)
- [ ] Procedencia de recursos: `unzip -l app/build/outputs/apk/beta/app-beta.apk` → solo `assets/campaign.json` (whitelist `syncCampaignAsset`)
- [ ] Resultados del motor: `:engine:test` dentro de `check.sh`

### Journey AC-1 (si hay dispositivo)

- [ ] Instalar build de ensayo (rehearsal) con `adb install`
- [ ] Jugar en modo avión (generar récord, progreso de mapa, sellos)
- [ ] Cerrar app (`adb shell am kill`)
- [ ] Reanudar y verificar datos persisten
- [ ] Actualizar sobre build anterior con `adb install -r`
- [ ] Verificar preservación: récord, bandeja, mapa de niveles y sellos
- [ ] Documentar evidencia antes/después

### Bloqueadores conocidos

- **Dispositivo/emulador ausente:** AC-1 no ejecutable; punto pendiente documentado (permitido por AC-2)
- **Clave de test ausente:** `assembleBeta` produce APK sin firmar; journey de actualización no ejecutable; punto pendiente documentado

## Referencias

- [T28 task sheet](tasks/T28.md)
- [T40 task sheet (contrato de actualización)](tasks/T40.md)
- [Manual tests](MANUAL-TESTS.md)
- [Performance evidence (T27)](performance.md)
- [Balance report (T26)](BALANCE.md)

---

**Entregado por:** T28 · Issue #28  
**Siguiente paso desbloqueado:** T40 (Local Duel beta) depende de T28 + T39