# Essai automatique sur Android virtuel : moteur, assemblage, MP3, arrêt d'un direct, puis l'écran de l'app.
O=/tmp/essai; mkdir -p $O; P=ci.kngpa.dloader
adb install -g app/build/outputs/apk/debug/*x86_64*.apk
adb install -g app/build/outputs/apk/androidTest/debug/*.apk
adb shell settings put global hide_error_dialogs 1
adb logcat -c
timeout 900 adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee $O/tests.txt
adb logcat -d -s ESSAI:V AndroidRuntime:E > $O/journal.txt
adb logcat -c
adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8" -n $P/.MainActivity
sleep 25; adb exec-out screencap -p > $O/1-infos.png
tap() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null
  B=$(python3 -c "
import re,sys
m=re.search(r'text=\"'+sys.argv[1]+r'\".*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('/tmp/u.xml').read())
print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('')" "$1"); echo "$1 -> $B" >> $O/tests.txt; [ -n "$B" ] && adb shell input tap $B; }
tap "480p"; adb exec-out screencap -p > $O/1b.png; tap "Télécharger"
sleep 12; adb exec-out screencap -p > $O/2-en-cours.png
sleep 90; adb exec-out screencap -p > $O/3-fini.png
adb shell ls -la "/sdcard/Download/Dloader\ RS/" >> $O/tests.txt
adb logcat -d -s AndroidRuntime:E >> $O/journal.txt
