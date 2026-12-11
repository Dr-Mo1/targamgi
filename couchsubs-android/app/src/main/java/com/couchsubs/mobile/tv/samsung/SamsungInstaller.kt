// SPDX-License-Identifier: AGPL-3.0-only
// Masaüstündeki windows/src/CouchSubs.TvInstall/Samsung/SamsungTvInstaller.cs'in telefon karşılığı: mantık aynıdır,
// sdb ve imza TizenSdb.Core yerine bu klasördeki Kotlin kodudur.
package com.couchsubs.mobile.tv.samsung

import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kurulumun TV ile konuşan kısmı; testlerde gerçek TV yerine sahtesi kullanılır. */
interface SamsungTvShell {
    /** Hazır (imzalı) paketi gönderip `vd_appinstall` ile kurar; TV'nin bütün çıktısını döner. */
    fun install(): String
    fun shell(command: String): String
}

/** Her adım ve TV'nin bütün yanıtları buraya yazılır (masaüstündeki tvinstall.log). */
class InstallLog(val file: File?) {
    private val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    @Synchronized
    fun write(line: String) {
        val target = file ?: return
        runCatching {
            target.parentFile?.mkdirs()
            // Günlük büyümesin: 512 KB'ı geçince baştan başlar.
            if (target.length() > 512 * 1024) target.delete()
            target.appendText("${format.format(Date())} $line\n")
        }
    }
}

/** Kurulumun ilerleyişi; arayüz her adımı Türkçe gösterir. PAIRING ve APPROVE_ON_TV Android TV'nin, KEY LG'nindir. */
enum class InstallStep { CONNECTING, READING, SIGN_IN, CERTIFICATE, SIGNING, INSTALLING, UNINSTALLING, LAUNCHING, PAIRING, APPROVE_ON_TV, KEY, OPEN_PLAY }

/**
 * CouchSubs'ın Samsung TV uygulamasını geliştirici modu açık TV'ye bu telefondan kurar: TV'nin DUID'ini okur, gerekirse
 * Samsung hesabıyla TV'ye özel sertifika alır, paketi imzalar, kurar ve açar. Çağrılar bloklar; IO iş parçacığında çalışır.
 *
 * @param signIn Sertifika yoksa çağrılır; Samsung girişi bitene kadar bloklar (arayüz giriş sayfasını gösterir).
 */
class SamsungInstaller(
    private val host: String,
    private val profilesDirectory: File,
    private val adbKey: () -> AdbKey,
    private val certificates: SamsungCertificates,
    private val signIn: (() -> SamsungAccount)?,
    private val progress: (InstallStep) -> Unit = {},
    private val log: InstallLog = InstallLog(null),
) {
    companion object {
        const val APP_ID = "CouchSubsT.CouchSubs"
        const val PACKAGE_ID = "CouchSubsT"

        /** Desteklenen en eski Tizen: 2.4 (2016, deneysel; #71 e göre elle kurulumu çalışıyor). 2.3 ve eskisi reddedilir. */
        const val MINIMUM_TIZEN = "2.4"

        /** Bu sürüme kadar (dahil) TV, kurulumdan önce dağıtıcının cihaz profilini (device-profile.xml) ister. */
        const val DEVICE_PROFILE_UP_TO = "4.0"

        /** `0 was_execute` yanıtı uygulamanın açıldığını söylüyor mu ("app_id[…] launched"; Windows/Mac/iPhone ile aynı). */
        fun sdbLaunched(reply: String): Boolean = reply.contains("] launched") && !reply.contains("fail", ignoreCase = true)

        fun isTooOld(platform: String) =platform.isNotEmpty() && SamsungDiagnostics.isNewer(MINIMUM_TIZEN, platform)

        fun needsDeviceProfile(platform: String) =
            platform.isNotEmpty() && !isTooOld(platform) && !SamsungDiagnostics.isNewer(platform, DEVICE_PROFILE_UP_TO)

        private val duidPattern = Regex("""^[A-Za-z0-9_\-+=/]{8,}$""")
        fun isDuid(text: String) = duidPattern.matches(text)

        internal fun safeName(duid: String) = duid.replace(Regex("""[^A-Za-z0-9_\-]"""), "_")

        /**
         * Kurar; TV başka sertifikayla kurulmuş eski kopya ya da paket kimliği yüzünden reddederse eski kopyayı kaldırıp
         * bir kez daha dener. Sonuç yine başarısızsa TV'nin söylediği sebeple [SamsungInstallException] atar.
         *
         * @param alternative İki deneme de sebepsiz (yalın `[118]`) başarısız olursa çağrılır: başka biçimde hazırlanmış
         * paketi sıraya koyup adını döner (yoksa null); o paketle üçüncü kez denenir.
         * @param keepExisting TV'deki kopyaya dokunulmaz (`vd_appuninstall` yok): Tizen 2.x'te TV'de CouchSubs varsa ya da
         * liste okunamadıysa. 2016 TV'de Tizen Studio ile elle kurulmuş, çalışan kopya kurtarma adımında silinmesin
         * (docs/tv-samsung.md, #638). Sebepsiz `[118]`'de [alternative] yine bir kez denenir.
         */
        fun installWithRecovery(tv: SamsungTvShell, progress: (InstallStep) -> Unit, log: InstallLog, alternative: (() -> String?)? = null,
                                keepExisting: Boolean = false) {
            val output = tv.install()
            log.write("مخرجات التثبيت (vd_appinstall):\n${output.trim()}")
            val problem = SamsungDiagnostics.classify(output)
            if (problem == InstallProblem.NONE) return
            log.write("فشل التثبيت: $problem")
            if (keepExisting && SamsungDiagnostics.removingOldCopyMayHelp(problem)) {
                log.write("يوجد تطبيق مثبّت على التلفزيون أو تعذّرت قراءة القائمة؛ لن تُحذف النسخة القديمة.")
                val kept = if (problem == InstallProblem.OTHER) alternative?.invoke() else null
                if (kept != null) {
                    val second = tv.install()
                    log.write("المحاولة الثانية ($kept) مخرجات التثبيت:\n${second.trim()}")
                    val secondProblem = SamsungDiagnostics.classify(second)
                    if (secondProblem == InstallProblem.NONE) return
                    throw SamsungInstallException(SamsungDiagnostics.toError(secondProblem), SamsungDiagnostics.summary(second))
                }
                throw SamsungInstallException(SamsungDiagnostics.toError(problem), SamsungDiagnostics.summary(output))
            }
            if (!SamsungDiagnostics.removingOldCopyMayHelp(problem))
                throw SamsungInstallException(SamsungDiagnostics.toError(problem), SamsungDiagnostics.summary(output))
            progress(InstallStep.UNINSTALLING)
            fun remove(): String {
                val removal = StringBuilder()
                for (id in listOf(PACKAGE_ID, APP_ID)) {
                    try {
                        removal.append("$id: ${tv.shell("0 vd_appuninstall $id").trim()}\n")
                    } catch (error: IOException) {
                        removal.append("$id: ${error.message}\n")
                    }
                }
                return removal.toString().trim()
            }
            log.write("محاولة إزالة النسخة القديمة:\n${remove()}")
            val retry = tv.install()
            log.write("المحاولة الثانية — مخرجات التثبيت:\n${retry.trim()}")
            val retryProblem = SamsungDiagnostics.classify(retry)
            if (retryProblem == InstallProblem.NONE) return
            // TV iki kez de sebep söylemediyse (yalın [118]) ve başka biçimde hazırlanabilen paket varsa onunla bir kez daha.
            val label = if (problem == InstallProblem.OTHER && retryProblem == InstallProblem.OTHER) alternative?.invoke() else null
            if (label != null) {
                log.write("محاولة إزالة النسخة القديمة:\n${remove()}")
                val last = tv.install()
                log.write("المحاولة الثالثة ($label) — مخرجات التثبيت:\n${last.trim()}")
                val lastProblem = SamsungDiagnostics.classify(last)
                if (lastProblem == InstallProblem.NONE) return
                throw SamsungInstallException(SamsungDiagnostics.toError(lastProblem), SamsungDiagnostics.summary(last))
            }
            throw SamsungInstallException(SamsungDiagnostics.toError(retryProblem), SamsungDiagnostics.summary(retry))
        }
    }

    data class Result(val version: String, val installed: Boolean)

    /** Bu TV için kayıtlı geçerli sertifika var mı (giriş gerekmeden kurulabilir mi)? */
    fun profileFor(duid: String) = SigningProfile(File(profilesDirectory, safeName(duid)))

    /**
     * TV'deki CouchSubs sürümüne bakar; yoksa ya da [version]'dan eskiyse imzalayıp kurar, sonra uygulamayı açar.
     * @param wgt İmzasız paket (uygulamayla gelir).
     */
    fun ensureInstalled(wgt: () -> ByteArray, version: String?): Result {
        log.write("--- بدء تثبيت سامسونج (من الهاتف): التلفزيون $host، الحزمة $version")
        try {
            val result = installCore(wgt, version)
            log.write(if (result.installed) "اكتمل التثبيت بنجاح." else "الإصدار ${result.version} مثبّت بالفعل على التلفزيون؛ لا يلزم التثبيت.")
            return result
        } catch (error: SamsungInstallException) {
            log.write("خطأ ${error.error}: ${error.detail}")
            throw error
        } catch (error: IOException) {
            // Adımların arasında TV bağlantıyı kapattı ya da yanıt vermedi: genel "kurulamadı"ya düşmesin.
            log.write("انقطع الاتصال: $error")
            throw SamsungInstallException(SamsungInstallError.CONNECTION_LOST, error.message ?: error.javaClass.simpleName)
        } catch (error: Exception) {
            log.write("خطأ غير متوقع: $error")
            throw error
        }
    }

    /** Yalnız TV'deki CouchSubs sürümünü okur (kurmaz, açmaz); uygulama yoksa null. Güncelleme denetimi için. */
    fun installedVersion(): String? = connect().use { readInstalledVersion(it) }

    /**
     * Kurulu TV uygulamasını geliştirici bağlantısıyla (sdb, `was_execute`) açar; arka plandaysa öne getirir (Windows, Mac ve
     * iPhone'daki bekçiyle aynı). sdb izin sormaz, TV'de bildirim çıkarmaz. Geliştirici modu kapalıysa ya da Host PC IP başka
     * cihazınsa false.
     */
    fun openApp(): Boolean {
        log.write("--- سامسونج: تطبيق التلفزيون غير متصل، جارٍ فتحه (التلفزيون $host)")
        return try {
            connect().use { device ->
                val reply = device.shell("0 was_execute $APP_ID")
                log.write("فتح التطبيق: ${reply.trim()}")
                sdbLaunched(reply)
            }
        } catch (error: Exception) {
            log.write("تعذّر فتح التطبيق: ${error.message}")
            false
        }
    }

    private fun installCore(wgt: () -> ByteArray, version: String?): Result {
        progress(InstallStep.CONNECTING)
        connect().use { device ->
            progress(InstallStep.READING)
            val capabilities = device.capability()
            val platform = capabilities["platform_version"]?.trim() ?: ""
            val toolPath = capabilities["sdk_toolpath"]?.trim()?.takeIf { it.isNotEmpty() } ?: "/opt/usr/apps/tmp"
            log.write("التلفزيون: Tizen ${platform.ifEmpty { "?" }}، مسار الأدوات $toolPath")
            if (isTooOld(platform)) throw SamsungInstallException(SamsungInstallError.TOO_OLD, "Tizen $platform")
            if (platform.isNotEmpty() && SamsungDiagnostics.isNewer("5.0", platform)) log.write("Tizen $platform: موديل 2016–2018، الدعم تجريبي.")

            val onTv = readInstalledVersion(device)
            // "CouchSubs yok" ile "liste okunamadı" ayrılsın (Tizen 2.x'te okunamayan listede kopya kaldırılmaz).
            val listRead = lastListRead
            if (version != null && onTv != null && !SamsungDiagnostics.isNewer(version, onTv)) {
                launch(device)
                return Result(onTv, false)
            }
            log.write(if (onTv == null) "تطبيق التلفزيون غير مثبّت؛ جارٍ التثبيت." else "المثبّت على التلفزيون $onTv، جارٍ تثبيت ${version ?: "إصدار جديد"}.")

            val duid = readDuid(device)
            log.write("معرّف التلفزيون (DUID): $duid")
            var profile = profileFor(duid)
            log.write("الشهادة المحفوظة: ${profile.describe(Date(), duid)}")
            if (!profile.isValid() || !profile.isFor(duid)) {
                val login = signIn ?: throw SamsungInstallException(SamsungInstallError.LOGIN_FAILED, "يلزم تسجيل الدخول")
                progress(InstallStep.SIGN_IN)
                log.write("في انتظار تسجيل الدخول بحساب سامسونج.")
                val account = login()
                log.write("اكتمل تسجيل الدخول إلى سامسونج؛ جارٍ طلب الشهادة.")
                progress(InstallStep.CERTIFICATE)
                profile = certificates.create(duid, account, profile)
                log.write("الشهادة الجديدة: ${profile.describe(Date(), duid)}")
            }

            if (needsDeviceProfile(platform)) pushDeviceProfile(device, profile, toolPath)

            progress(InstallStep.SIGNING)
            val key = profile.privateKey()
            // Tizen 2.x (2016): #71'de çalışan config.xml ve SHA-256 imza; TV yine yalın [118] derse yalın paket (#638).
            val legacy = LegacyTizenPackage.applies(platform)
            val digest = if (legacy) WgtSigner.Digest.SHA256 else WgtSigner.Digest.SHA512
            fun sign(unsigned: ByteArray) = WgtSigner.sign(unsigned,
                WgtSigner.Signer(key, SamsungCertificates.chain(profile.author())),
                WgtSigner.Signer(key, SamsungCertificates.chain(profile.distributor())), digest)
            val original = wgt()
            val signed = if (legacy) {
                sign(LegacyTizenPackage.adapt(original)).also {
                    log.write("Tizen $platform: تم تكييف الحزمة للموديلات القديمة.")
                    log.write("Tizen $platform: تم التوقيع بخوارزمية SHA-256.")
                }
            } else sign(original)
            log.write("تم توقيع الحزمة (${signed.size} بايت).")
            progress(InstallStep.INSTALLING)
            try {
                val shell = SdbShell(device, signed, toolPath)
                var lean = false
                val alternative: (() -> String?)? = if (!legacy) null else {
                    {
                        shell.signed = sign(LegacyTizenPackage.adapt(original, lean = true))
                        lean = true
                        log.write("Tizen $platform: تم تجهيز الحزمة المبسّطة بتوقيع SHA-256.")
                        "حزمة مبسّطة"
                    }
                }
                installWithRecovery(shell, progress, log, alternative, keepExisting = legacy && (onTv != null || !listRead))
                if (legacy) log.write("Tizen $platform: تم تثبيت ${if (lean) "الحزمة المبسّطة" else "الحزمة الكاملة"} بتوقيع SHA-256.")
            } catch (error: SamsungInstallException) {
                if (error.error == SamsungInstallError.CERTIFICATE_REJECTED) {
                    // TV bu sertifikayı kabul etmiyor; bir sonraki denemede Samsung'dan yenisi istensin.
                    profile.discard()
                    log.write("تم إلغاء الشهادة المحفوظة؛ ستُطلب شهادة جديدة في المحاولة القادمة.")
                }
                if (!legacy || onTv == null) throw error
                // Tizen 2.x: TV'deki kopya (ör. Tizen Studio ile elle kurulmuş) yerinde; yeni paket kurulamadı diye
                // çalışan uygulama "kurulamadı" gösterilmez, o açılır (#638).
                log.write("Tizen $platform: تعذّر تثبيت الحزمة الجديدة (${error.error})؛ سيتم الإبقاء على الإصدار $onTv وفتحه.")
                launch(device)
                return Result(onTv, false)
            }
            val after = readInstalledVersion(device)
            if (version != null && after != null && SamsungDiagnostics.isNewer(version, after))
                throw SamsungInstallException(SamsungInstallError.INSTALL_FAILED,
                    "انتهى التلفزيون من التثبيت لكن الإصدار $after ما زال عليه (كان يجب تثبيت $version)")
            launch(device)
            return Result(after ?: version ?: "", true)
        }
    }

    /** Son `vd_applist` okunabildi mi. */
    private var lastListRead = false

    private fun readInstalledVersion(device: SdbConnection): String? = try {
        lastListRead = false
        val listing = device.shell("0 vd_applist")
        lastListRead = true
        SamsungDiagnostics.installedVersion(listing).also {
            log.write("قائمة تطبيقات التلفزيون (vd_applist): ${if (it == null) "غير مثبّت" else "الإصدار $it"} (${listing.length} حرف)")
        }
    } catch (error: IOException) {
        log.write("تعذّرت قراءة قائمة تطبيقات التلفزيون (vd_applist): ${error.message}")
        null
    }

    /** Uygulamayı açar; açılmasa da kurulum başarılıdır. */
    private fun launch(device: SdbConnection) {
        progress(InstallStep.LAUNCHING)
        try {
            log.write("فتح التطبيق على التلفزيون: ${device.shell("0 was_execute $APP_ID").trim()}")
        } catch (error: IOException) {
            log.write("تعذّر فتح التطبيق تلقائيًا (اكتمل التثبيت): ${error.message}")
        }
    }

    /** Tizen 3.0–4.0: sertifika alınırken saklanan cihaz profili TV'nin `sdk_toolpath` klasörüne gönderilir. */
    private fun pushDeviceProfile(device: SdbConnection, profile: SigningProfile, toolPath: String) {
        if (!profile.deviceProfileFile.exists()) {
            log.write("ملف تعريف الجهاز (device-profile.xml) غير موجود؛ جارٍ المتابعة بدونه.")
            return
        }
        val remote = "$toolPath/device-profile.xml"
        try {
            device.push(profile.deviceProfileFile.readBytes(), remote)
            log.write("تم إرسال ملف تعريف الجهاز: $remote")
        } catch (error: IOException) {
            log.write("تعذّر إرسال ملف تعريف الجهاز ($remote): ${error.message}")
        }
    }

    private fun connect(): SdbConnection = try {
        SdbConnection.connect(host, adbKey()).also { log.write("تم الاتصال بالتلفزيون عبر sdb ($host:${SdbConnection.PORT}).") }
    } catch (error: IOException) {
        throw SamsungInstallException(SamsungInstallError.UNREACHABLE, "sdb $host:${SdbConnection.PORT}: ${error.message}")
    }

    private fun readDuid(device: SdbConnection): String {
        // Yavaş TV'lerde ilk yanıt boş gelebiliyor; birkaç kez dene.
        var last = ""
        repeat(3) {
            last = device.shell("0 getduid")
            val duid = last.split('\n')[0].trim()
            if (isDuid(duid)) return duid
            Thread.sleep(500)
        }
        throw SamsungInstallException(SamsungInstallError.UNREACHABLE,
            "تعذّرت قراءة معرّف التلفزيون (DUID)؛ رد التلفزيون: ${last.trim().ifEmpty { "فارغ" }}")
    }

    /** Gerçek TV: paket `sdk_toolpath`'e gönderilir ve `vd_appinstall` ile kurulur. */
    private class SdbShell(private val device: SdbConnection, var signed: ByteArray, private val toolPath: String) : SamsungTvShell {
        private val remote = "$toolPath/couchsubs-%08x.wgt".format(SecureRandom().nextInt())

        /** TizenSdb'deki gibi hata da çıktıya yazılır; tanı çıktıdan yapılır. */
        override fun install(): String {
            val output = StringBuilder()
            try {
                device.push(signed, remote)
                output.append("Push complete.\n")
                output.append(device.shell("0 vd_appinstall $APP_ID $remote"))
            } catch (error: Exception) {
                output.append("\ninstall failed: ${error.javaClass.simpleName}: ${error.message}\n")
            }
            return output.toString()
        }

        override fun shell(command: String) = device.shell(command)
    }
}
