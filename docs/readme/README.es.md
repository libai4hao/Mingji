<div align="center">

<img src="../images/mingji-icon.png" alt="Icono de Mingji" width="80" />

# Mingji 明迹

Descubre qué hacen las aplicaciones en primer y segundo plano y decide si conservarlas, restringirlas, deshabilitarlas o desinstalarlas.
<br>Para usuarios de Android dispuestos a completar una configuración de depuración inalámbrica: sin root ni computadora, los registros se guardan en el teléfono.

**[Descargar el APK](https://github.com/libai4hao/Mingji/releases/latest)**

<sub>Android 11 o posterior · ARM64 · APK de unos 6 MB · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · **Español** · [Deutsch](README.de.md) · [Français](README.fr.md) · [हिन्दी](README.hi.md) · [Bahasa Indonesia](README.id.md) · [Português (Brasil)](README.pt-BR.md) · [Русский](README.ru.md)

<sub>Los enlaces de idioma son traducciones del README; la interfaz de la app solo admite chino e inglés.</sub>

</div>

> **Este repositorio es una compilación personal.** Es una bifurcación personal de [ybblab/Jiumi](https://github.com/ybblab/Jiumi), renombrada Mingji, con su propio nombre de paquete `com.libai4hao.mingji` y un certificado de firma generado localmente. No comparte ni el nombre de paquete ni la clave de firma con el Jiumi original ni con compilaciones anteriores, así que ninguna puede instalarse encima de otra ni actualizarla. El enlace «Descargar el APK» de arriba lleva a las [versiones de este repositorio](https://github.com/libai4hao/Mingji/releases/latest). Antes de cambiar desde una compilación anterior, exporta tus registros en la app: desinstalar borra los datos locales de monitorización y las copias de los archivos de instalación de las apps eliminadas desde Mingji (si quieres conservar alguna, restáurala antes en Apps › Uninstalled), y los archivos exportados se quedan donde los guardaste.

> Esta página es una traducción del inglés.

> Nota sobre cambios recientes: «Desinstalar para todos los usuarios» solo aparece en el modo experto; las lecturas repetidas de la lista de apps se pliegan por defecto en «Atención»; exporta los datos antes de cambiar de compilación.

## Vistazo a la aplicación

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="Actividad de 30 días con mapa de calor" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="Tendencia de 7 días con mapa de calor" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="Aplicaciones ordenadas por accesos y actividad en segundo plano" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="Curva de actividad de una aplicación durante 30 días" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="Cronología de la actividad de las aplicaciones" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="Actividad agrupada por tipo" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="Aplicaciones agrupadas por origen" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="Cuatro modos de inicio: depuración inalámbrica, depuración por red, Shizuku y root" /></a>
</p>

<p align="center"><sub>Estas pantallas usan datos de ejemplo. Las aplicaciones y las direcciones son ficticias. Toca una imagen para ampliarla.</sub></p>

## Funciones

### Comprender la actividad

| Función | Qué puedes hacer |
| --- | --- |
| Resumen de actividad | Consulta el total, la tendencia, la media, el máximo y los accesos en segundo plano de **la sesión, hoy, 7 días o 30 días**. Toca la curva o desliza el dedo sobre ella para ver un intervalo. Los intervalos sin monitorización ni registros se marcan como **No records**. |
| Requiere atención | Usa el **mapa de calor** para ver qué días y horas destacan y revisa envíos de datos en segundo plano, actividad sensible en segundo plano, lecturas repetidas en poco tiempo e intentos repetidos tras una denegación. Las lecturas repetidas de la lista de apps y del uso se pliegan aparte: no avisan ni colorean el mapa de calor. |
| Clasificación por aplicación | Encuentra las aplicaciones más activas por accesos totales o en segundo plano y compara los datos a los que accedieron. El trabajo rutinario del sistema aparece plegado en una sección aparte. |
| Detalles de la aplicación | Sigue una sola aplicación con la misma curva. Toca un tipo de dato para mostrar solo ese tipo en la curva y la cronología. En el perfil de la aplicación se ve lo que el teléfono informa sobre ella. |
| Registros de actividad | Consulta **56 tipos de acceso en 12 grupos**, entre ellos la ubicación, el portapapeles y los identificadores del dispositivo. Puedes ver los registros por hora, aplicación o tipo, y filtrar la actividad en segundo plano. |
| Actividad de red | Consulta las direcciones de conexión y las mediciones de tráfico disponibles para cada aplicación. Si activas el registro de dominios, cada conexión muestra también el dominio al que corresponde. |
| Historial del sistema | Abre los detalles de una aplicación para consultar los registros y totales de acceso a permisos que conserva Android, incluida parte de la actividad anterior al inicio de la monitorización. |
| Perfil de la aplicación | Abre los detalles de una aplicación para ver lo que el teléfono informa sobre ella: versión y niveles de SDK, tamaño del APK y divisiones, HTTP en claro y depurable, ID de usuario compartido, huellas del certificado de firma (toca para copiar), aplicaciones que comparten su UID o su firmante, bibliotecas nativas por arquitectura y los componentes declarados de los cuatro tipos. Solo lo que informa el teléfono; en las listas largas se muestran primero las 20 primeras entradas. |
| Límites en segundo plano | En los detalles de una aplicación puedes ver si se está ejecutando y forzar su detención cuando haga falta; incluirla en el grupo de espera Restringido del sistema o deshacerlo; cancelar o restaurar su exención de batería. Cada cambio pide confirmación y luego vuelve a leer el estado del sistema; aquí solo se pueden deshacer los límites que puso el propio Mingji. |
| Orden de las aplicaciones | En Settings › App management › App order puedes ordenar por nombre o, dentro de cada grupo, por fecha de instalación, desactivación o desinstalación, de más reciente a más antigua o al contrario. Las aplicaciones con fecha desconocida aparecen al final. |
| Exportar una aplicación | Desde los detalles de una aplicación, exporta los registros de esa aplicación: el mismo archivo que en Settings › Logs › Export logs, más `summary.md` (los totales del intervalo en una tabla, con una tabla por tipo de dato y otra por motivo de inicio de procesos) y `app/profile.json` (lo que el teléfono informa sobre la aplicación). |

### Monitorización y registros

| Función | Qué puedes hacer |
| --- | --- |
| Lista de autorización de la monitorización | Elige qué aplicaciones no monitorizar en **Settings › Monitoring › Monitoring allowlist**. Mingji no crea registros nuevos de ellas y oculta los guardados. Al quitar una, vuelven a mostrarse. La actividad del período excluido no se recupera. |
| Notificaciones | Durante la monitorización, una notificación muestra el tiempo transcurrido y un botón de detención. Puedes desactivarla en **Settings › Notifications**. Al detener, Mingji espera a que el monitor termine; si no se confirma en 30 segundos, la tarjeta explica el motivo y ofrece **End anyway**. Con **Show summary** muestra **los accesos de la sesión y cuántos fueron en segundo plano**, sin nombrar aplicaciones. Con **Attention alerts** recibirás un aviso cuando se detecte un nuevo motivo de atención, una vez por aplicación y motivo en cada sesión. Con el registro de dominios activado aparece además una notificación del registro de dominios que muestra su estado actual (registrando o en pausa) y permite detenerlo; el interruptor de aquí no la afecta. |
| Exportación de registros | En **Settings › Logs › Export logs**, guarda los registros de un período en un archivo ZIP: los registros uno por uno, las sesiones de monitorización, las tablas sin procesar y un `summary.md` con los totales y los motivos de inicio de procesos. |

## Gestión de aplicaciones

Las aplicaciones se agrupan por origen de instalación. Abre los detalles de una aplicación para revisar su actividad y decidir si quieres hacer algún cambio. Tú inicias las acciones de gestión. Después de cada cambio, Mingji consulta el estado en Android para confirmar que se aplicó. Si Android lo rechaza, Mingji muestra el motivo.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="Demostración web de la confirmación para deshabilitar una aplicación" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="Demostración web de la confirmación de desinstalación y el aviso de copia de seguridad" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="Demostración web de cómo restaurar una aplicación desinstalada o descartar su copia de seguridad" /></a>
</p>

| Acción | Qué ocurre |
| --- | --- |
| Permisos | Activa o desactiva los permisos uno por uno en **Permissions**, en los detalles de la aplicación. El interruptor **Manageable permissions** desactiva de una vez todos los permisos. Al volver a activar el interruptor, solo se restauran los que desactivó Mingji. Los permisos que bloquea el sistema aparecen como de solo lectura. Un permiso que el sistema concede junto con otro (conceder la ubicación precisa también concede la aproximada) aparece como «Granted through its group»; el interruptor de esa fila solo cambia la concesión explícita. Los interruptores de abajo, en System switches, desactivan o reactivan operaciones de la aplicación una por una; algunos sistemas no permiten que el shell cambie esas operaciones y el interruptor avisa de que no se pudo desactivar. |
| Resumen de permisos | En Settings › App management › Permission overview se ven, por grupo de permisos, qué permisos declaran las aplicaciones de este teléfono y cuántos están concedidos. Es de solo lectura; abre una aplicación para cambiar permisos en su propia página. |
| Acceso especial | En Settings › App management › Special access se ven, para mostrar sobre otras aplicaciones, modificar ajustes del sistema, acceso a todos los archivos y acceso al uso, las aplicaciones configuradas de forma explícita: las permitidas una por una y las rechazadas o ignoradas solo contadas. Es de solo lectura: estos permisos se cambian en los ajustes del sistema, y lo que el teléfono no informa se indica aparte. |
| Cambios realizados | En Settings › App management › Changes made here aparecen los cambios que hizo Mingji y que el sistema sigue indicando como vigentes, uno por línea: permisos desactivados, accesos especiales desactivados, grupo de espera Restringido y exención de batería retirada; Restore devuelve uno de ellos a su estado anterior. Las reglas de red se restauran en Network access. |
| Acceso a la red | En los dispositivos compatibles, puedes bloquear o restaurar el acceso a la red de una aplicación con el firewall de Android sin ocupar la ranura de VPN. El interruptor se bloquea y muestra el motivo si la aplicación comparte un UID con otras, si otra herramienta estableció la regla o si Mingji no puede confirmar que solo se verá afectada esa aplicación. |
| Deshabilitar o habilitar | Se deshabilita solo para el usuario actual; la aplicación y sus datos se conservan. Puedes volver a habilitarla en **Apps › Disabled**. Las aplicaciones deshabilitadas llevan un distintivo con un copo de nieve. |
| Habilitada de nuevo | Si Mingji detecta que una aplicación que deshabilitó vuelve a estar habilitada, la marca como **Re-enabled** en la lista y en sus detalles, y registra la hora de detección en la cronología. Si activas **Settings › App management › Disable again when re-enabled**, Mingji volverá a deshabilitarla. |
| Desinstalar una aplicación que instalaste | Escribe el nombre completo del paquete para confirmar. Antes de desinstalar, Mingji guarda una copia del APK base y de los APK divididos que tenga. Puedes intentar reinstalar la aplicación desde **Apps › Uninstalled**. Cada copia registra el paquete, la versión, el certificado de firma y el SHA-256 de cada APK; al restaurar se comprueban todos, y una copia hecha por un Mingji anterior o modificada después no se instala. **La desinstalación borra los datos de la aplicación. La copia de seguridad solo contiene los archivos de instalación.** |
| Desinstalar una aplicación preinstalada | Activa **Allow uninstalling preinstalled apps** en **Settings › App management** para desinstalar apps preinstaladas compatibles solo para el usuario actual; la copia de fábrica y los datos se conservan y pueden recuperarse desde Apps › Uninstalled. Solo con **Expert mode** activado aparece abajo «Desinstalar para todos los usuarios…»: se borra el paquete compartido, se eliminan los datos de todos los usuarios y perfiles de trabajo y no se puede deshacer en el teléfono (la copia solo cubre al usuario actual). La confirmación muestra el alcance y pide el nombre del paquete. |

El campo **Runs as**, en **Settings › App management**, indica con qué identidad se ejecutan estas acciones. Con root o con Shizuku iniciado como root, la deshabilitación y la habilitación de aplicaciones, y la desinstalación y la restauración de aplicaciones preinstaladas se ejecutan como root. Así Mingji puede cambiar aplicaciones del sistema que el teléfono no permite modificar al usuario shell. Con la depuración inalámbrica o por red, las acciones se ejecutan como usuario shell. Si el teléfono impide cambiar alguna aplicación del sistema, Mingji explica el motivo. El shell desinstala y restaura las aplicaciones que instalaste. Desinstalar solo afecta al usuario actual, así que se conserva cualquier copia en un perfil de trabajo o en un segundo espacio.

Los componentes esenciales del sistema están protegidos de forma predeterminada. Cambiar un componente del que depende el teléfono puede afectar a funciones del sistema. Mingji muestra un aviso antes de hacerlo.

## ¿Cómo detecta Mingji la actividad en segundo plano sin root?

Mientras se ejecutan las aplicaciones, Android genera registros de acceso a permisos, tablas de conexiones, trazas del sistema y registros de eventos. El monitor de Mingji lee las señales disponibles como **usuario shell**. La aplicación las organiza mediante reglas y las guarda en una base de datos en el teléfono. La monitorización no inyecta código en otras aplicaciones. Las acciones de deshabilitar o desinstalar aplicaciones, revocar permisos o cortar el acceso a la red requieren que las inicies desde la gestión de aplicaciones.

<p align="center"><img src="../images/how-it-works.en.png" alt="Las aplicaciones generan señales del sistema Android. El monitor de Mingji las lee como usuario shell y la aplicación organiza y guarda los registros en el teléfono. El registro opcional de dominios recibe las consultas DNS a través de una VPN local." width="900" /></p>

| Fuente de señales | Qué puede ver Mingji |
| --- | --- |
| Registros de acceso a permisos (AppOps) | Qué aplicación usó un permiso y cuándo, junto con el historial que conserva Android. |
| Tablas de conexiones | A qué direcciones se conectaron las aplicaciones. De forma predeterminada se toma una muestra cada cinco segundos. |
| Trazas del sistema (Perfetto) | Llamadas identificables a servicios del sistema y tráfico por conexión cuando el sistema lo admite. |
| Registros de eventos | Cuándo se inició un proceso y qué motivo registró Android. |

### Cuatro formas de conexión

| Método | Ideal para | Primera configuración | Tras reiniciar el teléfono |
| --- | --- | --- | --- |
| **Depuración inalámbrica** (recomendada) | La mayoría de los teléfonos, sin root ni ordenador | Conéctate a Wi-Fi e introduce un código una vez en el teléfono | El emparejamiento se conserva. Wi-Fi y la depuración inalámbrica deben estar activos |
| **Depuración por red** | Teléfonos con un puerto ADB ya abierto | Busca o introduce el puerto y autoriza en Android si se solicita. Sin código | El teléfono debe volver a abrir el puerto |
| **Shizuku** | Quienes ya usan Shizuku | Inicia Shizuku y autoriza a Mingji | Shizuku debe estar en ejecución |
| **Root** | Teléfonos con root | Autoriza a Mingji en el gestor de root | Funciona mientras se mantenga el permiso |

Los cuatro ejecutan el monitor como usuario shell. Solo con root, o con Shizuku iniciado como root, las acciones de gestión indicadas arriba se ejecutan como root.

> **Seguridad de la depuración por red:** Mingji solo se conecta a la dirección local del teléfono y nunca abre un puerto por ti. Un puerto abierto con `adb tcpip` u otro método similar suele ser accesible para otros dispositivos de la misma red. Úsalo solo en redes de confianza, no aceptes solicitudes de depuración desconocidas y cierra el puerto cuando no lo necesites.

El **registro opcional de dominios** usa una VPN local para recibir consultas DNS y solo las reenvía sin cambios a los servidores DNS de la red actual cuando Android permite DNS sin cifrar. El resto del tráfico va directamente a su destino. El registro de dominios ocupa la ranura de VPN del sistema. Si Android informa de que el DNS privado está cifrando consultas (también cuando el modo Automático lo ha activado) o hay un proveedor configurado (modo estricto), Mingji retira su VPN de DNS y deja que el sistema resuelva los nombres, en lugar de rebajarlos a DNS sin cifrar; el registro se reanuda automáticamente cuando la red deja de exigir cifrado. El DNS cifrado dentro de una aplicación (como DoH) queda fuera de su visibilidad. Mientras está activado, la notificación muestra el estado actual y un botón para detenerlo. Se vuelve a activar tras reiniciar el teléfono o actualizar Mingji, si el sistema deja que Mingji se inicie al arrancar (en algunos sistemas, como ColorOS, hay que permitirlo en el inicio automático); no lo hace si se ha revocado el permiso de VPN o si otra aplicación ocupa la ranura de VPN.

## Descargar e iniciar la monitorización

1. En un teléfono ARM64 con Android 11 o posterior, descarga e instala el APK desde [GitHub Releases](https://github.com/libai4hao/Mingji/releases/latest).
2. La primera vez que abras Mingji, elige cómo iniciarlo. Si usas la depuración inalámbrica, que es el método recomendado, conéctate a Wi-Fi y sigue las indicaciones para permitir las notificaciones y activar las opciones de desarrollador. Introduce el código de emparejamiento de seis dígitos que muestra el sistema en la notificación de Mingji. Si no puedes usar la notificación, toca “Can’t type in the notification?” en el paso 3 e introduce el código en pantalla dividida, en una ventana pequeña o desde el mosaico de Ajustes rápidos. Si ya hay un puerto ADB abierto, también puedes elegir la depuración por red.
3. Pulsa **Start monitoring** en la pantalla **Monitor**. Mientras la monitorización esté activa, aparecerá una notificación persistente. Puedes detenerla desde la notificación o desde la aplicación.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="Otras formas de emparejar: pantalla dividida o ventana pequeña" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="Otras formas de emparejar: mosaico de Ajustes rápidos" /></a>
</p>

Después de reiniciar el teléfono, actualizar Mingji o sufrir una interrupción del servicio de depuración, Mingji intenta reanudar la misma sesión cuando la conexión seleccionada está disponible, y de nuevo cuando vuelves a la aplicación. Si la tarjeta muestra **Monitoring interrupted**, restablece la conexión y pulsa **Resume**. El tiempo de interrupción no cuenta como tiempo de monitorización.

Si el monitor se detiene al usar la depuración por red, Mingji prueba el último puerto usado o vuelve a buscar un puerto local para reanudar la sesión. La tarjeta avisa si no encuentra un puerto o necesita autorización.

Si usas la depuración inalámbrica, activa también la depuración USB: sin ella, Android puede desactivar el servicio de depuración al perderse la conexión Wi-Fi y terminar la monitorización. **Settings › Connection › Backup connection** está desactivado de forma predeterminada y solo sirve si el sistema ya ofrece un puerto ADB restringido al propio teléfono. Mingji lo verifica y reutiliza, sin abrir otro.

**Si tienes problemas:** si fallan el emparejamiento o la conexión con la depuración inalámbrica, toca «Copy pairing diagnostics» en la página de emparejamiento; los ZIP de registros exportados también incluyen `diagnostics/pairing.log` y `diagnostics/monitor.txt` (sin registros de monitorización). Si el sistema rechaza una acción de gestión, la página muestra el motivo devuelto, y la solicitud y la salida completas están en Settings › App management › Management log y en `raw/user_actions.csv` de una exportación. Adjunta estos diagnósticos al informar de un problema y elimina antes lo que no quieras compartir.

## Privacidad y limitaciones

- **Los registros se guardan en el teléfono.** Mingji no tiene cuentas ni sube los registros de monitorización. Puede buscar actualizaciones en GitHub. Si decides actualizar, Mingji descarga el APK y verifica su tamaño, su hash SHA-256 y su firma. Puedes desactivar la búsqueda de actualizaciones.
- **Los registros describen la actividad y las conexiones.** Mingji puede mostrar que se usó un permiso o que se denegó un acceso. No puede ver mensajes, contraseñas ni el contenido del tráfico de red.
- **La cobertura depende del sistema.** Las conexiones breves pueden terminar entre dos muestras y algunas acciones, como la lectura directa de archivos, pueden no producir señales utilizables. Las estadísticas de tráfico por conexión requieren Android 14 o posterior y que el sistema las admita. Para reducir los falsos avisos, Mingji omite parte de la actividad que no puede confirmar.
- **El resumen y la clasificación cuentan de forma distinta.** El resumen se completa con los recuentos por intervalos que conserva Android y puede incluir tiempo anterior a la monitorización. La clasificación solo cuenta los registros individuales de Mingji. En sesiones de más de 30 días, el resumen **Session** y el resumen de la notificación solo cuentan los 30 días más recientes que aún se conservan, el mismo intervalo que **30 days**.
- **Los registros se guardan 30 días.** Los datos de monitorización más antiguos se eliminan a medida que avanza la ventana; lo que hiciste con las apps se conserva. Las exportaciones, el resumen y la clasificación abarcan esa ventana.
- **La monitorización consume más batería.** El consumo depende de la actividad de las aplicaciones. Cuando dejes de necesitarla, detén la monitorización desde la notificación.

## Compilar desde el código fuente

Se necesitan JDK 17 y el SDK de Android.

```sh
cd code
./gradlew :app:assembleDebug
```

Las categorías de monitorización, las reglas de los avisos y las aplicaciones protegidas se configuran en el [directorio de reglas](../../code/app/src/main/assets/rules/). Consulta [CONTRIBUTING.md](../../CONTRIBUTING.md) para conocer la estructura del código y cómo colaborar.

## Contribuciones y licencia

Los informes de problemas y las solicitudes de incorporación de cambios son bienvenidos. Informa de los problemas de seguridad por vía privada siguiendo las instrucciones de [SECURITY.md](../../SECURITY.md).

Mingji se distribuye bajo la [licencia Apache 2.0](../../LICENSE). Los componentes de terceros y sus licencias figuran en [NOTICE](../../NOTICE). Usa Mingji solo en dispositivos que sean tuyos o que estés autorizado a usar.

## Historial de estrellas

<a href="https://www.star-history.com/#libai4hao/Mingji&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date&amp;theme=dark" />
    <img alt="Gráfico del historial de estrellas de Mingji en GitHub" src="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date" />
  </picture>
</a>

<div align="center">

**Si Mingji te ayuda a entender qué hacen tus aplicaciones, dale una ⭐ en GitHub.**

</div>
