# Fausto

**SYZYGY** convierte la pantalla en un CRT con bandas de fósforo y líneas de barrido. Toca el fondo para cambiar de canal. **Jr Tray** ilumina al personaje desde la esquina superior derecha. La trama toma los colores del tema y las ondas dejan ver la foto. Los rayos conservan sus tonos azul hielo y ámbar.

## Instalar en Android

Descarga el APK de la [última versión](https://github.com/Bauliere/fausto-wallpapers/releases/latest), ábrelo en el teléfono y, si Android lo solicita, autoriza esa instalación. Abre la app desde su icono de Fausto y elige **Establecer fondo de pantalla** en la vista previa de Android.

| Descarga | Android mínimo | Qué hace |
| --- | --- | --- |
| SYZYGY | 11 | CRT interactivo. En Android 11 y 12 usa un efecto de barrido simplificado. |
| Jr Tray | 11 | Retrato en trama con ondas y toques. En Android 11 y 12 la iluminación es fija y la revelación es más sencilla. |
| Fausto · Fondos diarios | 13 | Alterna las dos escenas y cambia la paleta a las 5:00, según la hora local del teléfono. |

Los APK requieren un dispositivo con fondos de pantalla animados. Funcionan con el selector de Android. La integración con el botón de paleta de Oma utiliza el enlace local de la configuración CRT, en el propio teléfono. En la edición diaria puedes elegir otra paleta durante el día. Para actualizar, instala encima el nuevo APK de la misma edición.

## Páginas OWL para OmaLauncher

Las dos ediciones individuales también están en [faces/bauliere](faces/bauliere). Cada archivo contiene las imágenes y el efecto. Requieren un launcher que entienda OWL 22. La animación por shader requiere Android 13 o superior. En versiones anteriores la página muestra una imagen fija. Los colores de la trama y del CRT se leen directamente del tema de Oma.

En Oma una **face** ocupa una página completa a la izquierda del inicio. El **APK** instala un fondo de Android que puede verse detrás de los iconos. Las imágenes WebP de cada carpeta son vistas estáticas de la página en los temas indicados.

## Enviar a la tienda desde GitHub

1. Crea un fork de [SimonSchubert/omarchy-widgets](https://github.com/SimonSchubert/omarchy-widgets) en la cuenta **Bauliere**.
2. En una rama de ese fork copia las dos carpetas de este repositorio, conservando los destinos `faces/bauliere/syzygy/` y `faces/bauliere/jr-tray/`. El ZIP **Fausto-OWL.zip** de la publicación ya incluye esa estructura.
3. En la raíz del fork ejecuta la comprobación con JDK 17 o posterior.

```sh
java -jar tools/owl.jar review . faces/bauliere/syzygy/face.owl faces/bauliere/jr-tray/face.owl
```

4. Abre un pull request desde la rama del fork hacia el repositorio de la tienda. Tras la revisión y la fusión, el catálogo se actualiza. Para una actualización cambia la versión de la página, regenera sus vistas y usa la misma carpeta.

Las vistas por tema incluidas se renderizaron con Skia a partir de los shaders OWL. Para capturarlas dentro de Oma en un emulador con la versión de depuración, usa el [script oficial de vistas de la tienda](https://github.com/SimonSchubert/omalauncher/blob/HEAD/scripts/store-previews.sh).

## Compilar

Se usan Python 3, JDK 17 y Android SDK Platform 35 con Build Tools 35. Elige `syzygy`, `jr-tray` o `diarios`. Proporciona un almacén de firma propio, su alias y su contraseña en la variable de entorno `TRAMA_SIGN_PASS`.

```sh
python build.py jr-tray --android-jar /ruta/android-35/android.jar --tools /ruta/build-tools/35.0.0 --keystore /ruta/firma.p12 --alias mi_alias --out Jr-Tray.apk
```

Para regenerar los archivos OWL con las imágenes incluidas, instala Pillow y ejecuta `python tools/make_faces.py`.

## Créditos

Instagram: **@Bauliere_**. Las escenas se inspiran en [CRT Warp](https://reactbits.dev/backgrounds/crt-warp), [Halftone Reveal](https://reactbits.dev/animations/halftone-reveal) y [Side Rays](https://reactbits.dev/backgrounds/side-rays) de React Bits. Las condiciones de los componentes se incluyen en los APK y en los archivos OWL. Consulta el [aviso de React Bits](android/jr-tray/assets/notices/React-Bits.txt).

Las ilustraciones y la fotografía conservan los derechos de sus titulares. Estas ediciones se comparten para su instalación personal y para su distribución gratuita como páginas completas en la tienda de OmaLauncher.

<!-- Instagram: @Bauliere_ -->
