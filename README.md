# אלבום משפחתי לטלוויזיה

שתי אפליקציות אנדרואיד: **"שלח לטלוויזיה"** לטלפון, ו**"אלבום משפחתי"** לטלוויזיה. האפיון המלא נמצא ב-[SPEC.md](SPEC.md).

## מבנה
- `phone/`: אפליקציית הטלפון.
- `tv/`: אפליקציית הטלוויזיה.
- `shared/`: קוד משותף לשתיהן.
- `deploy-tv.cmd` ו-`deploy-phone.cmd`: בנייה והתקנה בפקודה אחת.
- `dist/`: קובצי APK מוכנים, להתקנה בשליחת קובץ (נוצרים בכל הרצה של סקריפט התקנה).

## הכנה חד-פעמית בטלוויזיה
1. **מצב מפתח:**
   - ב-Google TV: Settings ← System ← About. לוחצים 7 פעמים על Android TV OS build.
   - ב-Android TV הישן: Settings ← Device Preferences ← About. לוחצים 7 פעמים על Build.
2. **הפעלת דיבאג:** ב-Developer options מפעילים USB debugging. אם יש גם Network debugging או ADB over network, מפעילים גם אותו.
3. **כתובת ה-IP:** נמצאת ב-Settings ← Network & Internet ← הרשת המחוברת, למשל `192.168.1.50`.
4. **אישור בהתקנה הראשונה:** מופיעה בטלוויזיה שאלה אם לאשר את המחשב. בוחרים Always allow ו-OK.

## הכנה חד-פעמית בטלפון
1. Settings ← About phone. לוחצים 7 פעמים על Build number.
2. ב-Developer options מפעילים USB debugging.
3. מחברים את הטלפון למחשב בכבל, ובטלפון מאשרים את המחשב (Always allow).

## התקנה
הפקודות רצות מתיקיית הפרויקט.

```powershell
.\deploy-tv.cmd 192.168.1.50
```
- כדי להתקין על שתי הטלוויזיות, כותבים את שתי הכתובות עם פסיק ביניהן.
- הכתובות נשמרות, כך שבפעם הבאה מספיק `.\deploy-tv.cmd` בלי כתובת.

```powershell
.\deploy-phone.cmd
```
הפקודה מתקינה על כל טלפון שמחובר בכבל.

**אם הטלוויזיה לא מתחברת בכתובת בלבד** (טלוויזיות חדשות עם Wireless debugging):
1. ב-Developer options פותחים את Wireless debugging ובוחרים Pair device with pairing code.
2. מריצים את הפקודה הבאה. הכתובת הראשונה היא מהמסך הראשי של Wireless debugging, ו-`PairAddress` ו-`PairCode` הם מחלון הצימוד:

```powershell
.\deploy-tv.cmd 192.168.1.50:41235 -PairAddress 192.168.1.50:37099 -PairCode 123456
```

**התקנה בלי מחשב:** שולחים את הקובץ מ-`dist\` (למשל בוואטסאפ) ופותחים אותו בטלפון. צריך לאשר "התקנה ממקורות לא ידועים".
