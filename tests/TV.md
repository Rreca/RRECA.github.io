# Pruebas de Nudos TV por red local

Desde la raíz del proyecto, con Node y un JDK 17 en el PATH, ejecutá en PowerShell las siguientes pruebas. Usá un certificado temporal de prueba distinto en cada ejecución.

```powershell
node tests/tv-link.test.cjs
$dir = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
keytool -genkeypair -keyalg EC -groupname secp256r1 -alias test -dname "CN=LocalTest" -validity 1 -storepass test-only -keystore "$dir/test.p12"
javac -encoding UTF-8 -d $dir.FullName tests/LanChannelTest.java android/app/src/main/java/com/nudos/app/LanChannel.java
java -cp $dir.FullName com.nudos.app.LanChannelTest "$dir/test.p12"
```

La prueba de Node usa un puente simulado y las bibliotecas reales de QR. La prueba Java conecta dos extremos TLS en memoria con el protocolo de la aplicación.

## Verificación en dispositivos

1. Instalá los APK de celular y Android TV. Desactivá los datos móviles y usá la misma red local con IPv4 privada y comunicación entre dispositivos habilitada.
2. Creá un nudo local en la TV y otro diferente en el celular. En la TV elegí **Vincular celular**. Desde **Análisis → Datos** del teléfono, escaneá el QR antes de tres minutos.
3. Comprobá que aparezca el nudo del teléfono. Cambiá su título y la meta diaria desde el celular. Verificá que la TV se actualice sin exportar.
4. Bloqueá el teléfono. Probá un reloj de dos minutos desde la TV, detenelo y marcá el nudo como hecho. Al abrir Nudos, comprobá que la acción se aplique una sola vez.
5. Salí de la TV con Atrás y volvé a abrirla. Comprobá que se reconecte sin QR y muestre el estado actualizado del celular. Repetí con la pantalla del celular apagada y después de interrumpir el WiFi.
6. Pausá desde la notificación y verificá que la TV espere. En el celular, tocá Reanudar. En la TV, elegí Volver al modo local y comprobá que los datos locales sigan intactos. Al abrir de nuevo debe seguir en modo local hasta elegir Reconectar celular.
7. Elegí Olvidar en ambos equipos y comprobá que vuelvan a pedir un QR. La versión 13.4 requiere un primer escaneo nuevo después de actualizar ambos equipos.

## Duración del reloj

- En modo local, abrí un nudo antiguo de 25 minutos y uno nuevo. Ambos deben iniciar en 05:00.
- Con las flechas, mové el borde de foco a 15. El reloj no cambia hasta pulsar OK. Al confirmar, verificá 15:00 y la misma tarea. Pulsar OK otra vez en 15 no reinicia el reloj.
- Detené el reloj y volvé a empezar. Debe arrancar en 05:00. En Desbloqueo mental, «Probar 2 min» sigue iniciando en 02:00.
- Repetí la prueba con ambos equipos actualizados y vinculados. Comprobá que el celular, el widget y la TV muestren el mismo tiempo. Verificá que al cumplirse el plazo original no suene una segunda alarma.
