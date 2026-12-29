package ir.tizpar.transfer

import ir.tizpar.t

class Explain(val title: String, val why: String, val next: String)

fun explain(p: Problem, detail: String): Explain = when (p) {
    Problem.NOT_INSTALLED -> Explain(t("برنامه نصب نیست", "App is not installed"),
        t("$detail روی این گوشی نصب نیست.", "$detail is not installed on this phone."),
        t("برنامه را نصب و یک بار اجرا کنید، بعد دوباره «اضافه کردن» را بزنید.", "Install and open it once, then tap Add again."))
    Problem.UNSUPPORTED_VERSION -> Explain(t("نسخهٔ پشتیبانی‌نشده", "Unsupported game version"),
        t("نسخهٔ منابع و نسخهٔ نصب‌شده فرق دارند: $detail", "Resource and installed versions differ: $detail"),
        t("هر دو گوشی را به یک نسخه به‌روز کنید و دوباره ارسال کنید.", "Update both phones to the same version and send again."))
    Problem.INCOMPATIBLE -> Explain(t("بستهٔ ناسازگار", "Incompatible package"),
        t("این بسته برای نسخهٔ دیگری از برنامه است: $detail", "This package is for a different edition: $detail"),
        t("همان نسخه (منطقه/ناشر) فرستنده را نصب کنید.", "Install the same edition as the sender."))
    Problem.NO_PERMISSION -> Explain(t("مجوز حافظه نداریم", "Storage permission unavailable"),
        t("دسترسی «تمام فایل‌ها» برای ShareX فعال نیست.", "All-files access is not enabled for ShareX."),
        t("مجوز را بدهید و دوباره امتحان کنید.", "Grant access and try again."))
    Problem.INACCESSIBLE -> Explain(t("پوشهٔ مقصد در دسترس نیست", "Destination folder is inaccessible"),
        t("اندروید اجازهٔ نوشتن در این مسیر را نمی‌دهد: $detail", "Android does not allow writing here: $detail"),
        t("برای Android/data و obb، ‏Shizuku را فعال کنید. برای PojavLauncher و Termux پوشه را انتخاب کنید.",
            "Enable Shizuku for Android/data and obb. For PojavLauncher and Termux, choose the folder."))
    Problem.NO_SPACE -> Explain(t("فضای کافی نیست", "Not enough storage"),
        t("برای کپی منابع فضای خالی کافی وجود ندارد.", "There is not enough free space to copy the resources."),
        t("مقداری فضا خالی کنید و دوباره بزنید؛ از ادامه کپی می‌شود.", "Free some space and tap again; copying continues."))
    Problem.CORRUPTED -> Explain(t("بسته ناقص یا خراب است", "Package is corrupted or incomplete"),
        t("فایل با اثرانگشت اصلی یکی نیست: $detail", "A file does not match its checksum: $detail"),
        t("از فرستنده بخواهید دوباره ارسال کند؛ فقط بخش‌های کم فرستاده می‌شود.", "Ask the sender to send again; only missing parts are sent."))
    Problem.INTERRUPTED -> Explain(t("درون‌ریزی قطع شد", "Import was interrupted"),
        t("برنامه پیش از پایان کار بسته شد.", "The app was closed before it finished."),
        t("دوباره «اضافه کردن» را بزنید؛ فایل‌های سالم دوباره کپی نمی‌شوند.", "Tap Add again; finished files are not copied twice."))
    Problem.COPY_FAILED -> Explain(t("منابع اضافه نشد", "Resources were not added"),
        t("کپی یا راستی‌آزمایی این مورد ناموفق بود: $detail", "Copying or verifying failed: $detail"),
        t("برنامهٔ مقصد را کامل ببندید و دوباره امتحان کنید.", "Close the destination app completely and try again."))
}
