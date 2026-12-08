package com.aistudio.gestocam.vnxrkq.voice

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class InstalledAppCandidate(
  val packageName: String,
  val activityName: String,
  val displayLabel: String,
  val normalizedLabel: String,
  val spokenAliases: Set<String>,
  val isSystemApp: Boolean,
)

data class AppMatchResult(
  val candidate: InstalledAppCandidate,
  val score: Float,
)

object AppLaunchMatcher {
  private val commonPackageAliases: Map<String, Set<String>> =
    mapOf(
      "com.google.android.youtube" to setOf("youtube", "yutub", "yu tub", "youtobe"),
      "com.whatsapp" to setOf("whatsapp", "wasap", "guatsap", "watsap"),
      "com.whatsapp.w4b" to setOf("whatsapp business", "wasap business"),
      "com.instagram.android" to setOf("instagram", "insta", "instagran"),
      "com.zhiliaoapp.musically" to setOf("tiktok", "tik tok", "tictoc"),
      "com.ss.android.ugc.trill" to setOf("tiktok", "tik tok", "tictoc"),
      "org.telegram.messenger" to setOf("telegram", "telegran"),
      "com.spotify.music" to setOf("spotify", "espotifai", "spotifai"),
      "com.netflix.mediaclient" to setOf("netflix", "neflis"),
      "com.android.chrome" to setOf("chrome", "crom", "navegador"),
      "com.google.android.gm" to setOf("gmail", "geimeil", "correo"),
      "com.google.android.apps.maps" to setOf("maps", "mapas", "google maps"),
      "com.google.android.googlequicksearchbox" to setOf("google", "gugle", "buscador"),
      "com.facebook.katana" to setOf("facebook", "feisbuk"),
      "com.twitter.android" to setOf("x", "twitter", "tuiter"),
      "com.android.settings" to setOf("configuracion", "ajustes", "preferencias"),
      "com.google.android.deskclock" to setOf("reloj", "alarma"),
      "com.android.deskclock" to setOf("reloj", "alarma"),
      "com.google.android.calculator" to setOf("calculadora"),
      "com.android.calculator2" to setOf("calculadora"),
      "com.google.android.calendar" to setOf("calendario", "agenda"),
      "com.android.camera" to setOf("camara"),
      "com.android.camera2" to setOf("camara"),
      "com.sec.android.app.camera" to setOf("camara"),
      "com.miui.camera" to setOf("camara"),
      "com.google.android.apps.photos" to setOf("fotos", "galeria"),
      "com.miui.gallery" to setOf("galeria", "fotos"),
      "com.sec.android.gallery3d" to setOf("galeria", "fotos"),
    )

  private val labelAliases: Map<String, Set<String>> =
    mapOf(
      "youtube" to setOf("yutub", "yu tub"),
      "whatsapp" to setOf("wasap", "guatsap", "watsap"),
      "instagram" to setOf("insta", "instagran"),
      "tiktok" to setOf("tik tok", "tictoc"),
      "spotify" to setOf("espotifai", "spotifai"),
      "chrome" to setOf("crom", "navegador"),
      "gmail" to setOf("geimeil", "correo"),
      "facebook" to setOf("feisbuk"),
      "twitter" to setOf("tuiter"),
      "settings" to setOf("configuracion", "ajustes"),
      "ajustes" to setOf("configuracion"),
      "configuracion" to setOf("ajustes"),
      "camera" to setOf("camara"),
      "photos" to setOf("fotos", "galeria"),
      "calculator" to setOf("calculadora"),
      "clock" to setOf("reloj"),
      "calendar" to setOf("calendario"),
      "messages" to setOf("mensajes"),
      "phone" to setOf("telefono"),
    )

  fun aliasesFor(packageName: String, normalizedLabel: String): Set<String> {
    val aliases = LinkedHashSet<String>()
    commonPackageAliases[packageName]?.let { aliases.addAll(it) }
    labelAliases[normalizedLabel]?.let { aliases.addAll(it) }
    // Add Spanish phonetic split for camelCase/spaced single words where useful
    if (normalizedLabel.contains(' ')) {
      aliases.add(normalizedLabel.replace(" ", ""))
    }
    return aliases
  }

  fun findBestMatch(
    query: String,
    candidates: List<InstalledAppCandidate>,
  ): AppMatchResult? {
    val normQuery = VoiceTextNormalizer.normalize(query)
    if (normQuery.length < 2 || candidates.isEmpty()) return null

    var best: AppMatchResult? = null
    for (candidate in candidates) {
      val score = scoreCandidate(normQuery, candidate)
      if (score >= 0.72f && (best == null || score > best.score)) {
        best = AppMatchResult(candidate = candidate, score = score)
      }
    }
    return best
  }

  private fun scoreCandidate(normQuery: String, candidate: InstalledAppCandidate): Float {
    val targets = buildList {
      add(candidate.normalizedLabel)
      addAll(candidate.spokenAliases)
    }

    var bestScore = 0f
    for (target in targets) {
      if (target.isBlank()) continue
      if (target == normQuery) {
        return if (!candidate.isSystemApp) 1.0f else 0.99f
      }
      if (target.startsWith(normQuery) || normQuery.startsWith(target)) {
        val ratio =
          minOf(target.length, normQuery.length).toFloat() /
            maxOf(target.length, normQuery.length).coerceAtLeast(1)
        if (ratio >= 0.55f) {
          bestScore = maxOf(bestScore, 0.86f + ratio * 0.10f)
        }
      }
      val dist = levenshtein(normQuery, target)
      val maxLen = maxOf(normQuery.length, target.length)
      val maxAllowedDist = if (maxLen <= 5) 1 else 2
      if (dist <= maxAllowedDist) {
        val sim = 1f - (dist.toFloat() / maxLen.coerceAtLeast(1))
        bestScore = maxOf(bestScore, sim)
      }
    }
    return bestScore
  }

  fun selectGrammarAppNames(
    candidates: List<InstalledAppCandidate>,
    maxApps: Int = 55,
  ): List<String> {
    if (candidates.isEmpty()) return emptyList()
    val prioritized =
      candidates.sortedWith(
        compareBy<InstalledAppCandidate>(
          { if (commonPackageAliases.containsKey(it.packageName)) 0 else 1 },
          { if (!it.isSystemApp) 0 else 1 },
          { it.normalizedLabel.length },
          { it.normalizedLabel },
        )
      )
    val names = LinkedHashSet<String>()
    for (app in prioritized) {
      if (names.size >= maxApps * 2) break
      if (app.normalizedLabel.length in 2..28) {
        names.add(app.normalizedLabel)
      }
      // Include key Spanish phonetic aliases for popular apps
      if (commonPackageAliases.containsKey(app.packageName)) {
        for (alias in app.spokenAliases) {
          if (alias.length in 2..28) {
            names.add(alias)
          }
        }
      }
    }
    return names.toList()
  }

  internal fun levenshtein(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
      curr[0] = i
      val ca = a[i - 1]
      for (j in 1..b.length) {
        val cost = if (ca == b[j - 1]) 0 else 1
        curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
      }
      val tmp = prev
      prev = curr
      curr = tmp
    }
    return prev[b.length]
  }
}

class AppLaunchResolver(
  context: Context,
  private val onAppsUpdated: (() -> Unit)? = null,
) {
  companion object {
    private const val TAG = "AppLaunchResolver"
  }

  private val appContext = context.applicationContext
  private val cachedApps = AtomicReference<List<InstalledAppCandidate>>(emptyList())
  private val receiverRegistered = AtomicBoolean(false)

  private val packageReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(ctx: Context?, intent: Intent?) {
        refreshInstalledApps()
        onAppsUpdated?.invoke()
      }
    }

  fun startWatching() {
    refreshInstalledApps()
    if (!receiverRegistered.compareAndSet(false, true)) return
    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addDataScheme("package")
      }
    runCatching {
        ContextCompat.registerReceiver(
          appContext,
          packageReceiver,
          filter,
          ContextCompat.RECEIVER_EXPORTED,
        )
      }
      .onFailure { err ->
        receiverRegistered.set(false)
        Log.w(TAG, "Failed to register package change receiver", err)
      }
  }

  fun stopWatching() {
    if (!receiverRegistered.compareAndSet(true, false)) return
    runCatching { appContext.unregisterReceiver(packageReceiver) }
  }

  fun refreshInstalledApps(): List<InstalledAppCandidate> {
    val pm = appContext.packageManager
    val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolveInfos: List<ResolveInfo> =
      runCatching {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
              queryIntent,
              PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
          } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(queryIntent, 0)
          }
        }
        .getOrDefault(emptyList())

    val ownPkg = appContext.packageName
    val byPkg = LinkedHashMap<String, InstalledAppCandidate>(resolveInfos.size)
    for (info in resolveInfos) {
      val activityInfo = info.activityInfo ?: continue
      val pkg = activityInfo.packageName ?: continue
      if (pkg == ownPkg) continue
      if (byPkg.containsKey(pkg)) continue
      val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
      val normalized = VoiceTextNormalizer.normalize(label)
      if (normalized.length < 2) continue
      val isSystem =
        (activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
          (activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
      byPkg[pkg] =
        InstalledAppCandidate(
          packageName = pkg,
          activityName = activityInfo.name,
          displayLabel = label,
          normalizedLabel = normalized,
          spokenAliases = AppLaunchMatcher.aliasesFor(pkg, normalized),
          isSystemApp = isSystem,
        )
    }

    val result = byPkg.values.toList()
    cachedApps.set(result)
    return result
  }

  fun grammarAppNames(): List<String> {
    val current = cachedApps.get().ifEmpty { refreshInstalledApps() }
    return AppLaunchMatcher.selectGrammarAppNames(current)
  }

  fun resolveLaunchIntent(query: String): Pair<InstalledAppCandidate, Intent>? {
    val current = cachedApps.get().ifEmpty { refreshInstalledApps() }
    val match = AppLaunchMatcher.findBestMatch(query, current) ?: return null
    val pm = appContext.packageManager
    val launchIntent =
      pm.getLaunchIntentForPackage(match.candidate.packageName)
        ?: Intent(Intent.ACTION_MAIN).apply {
          addCategory(Intent.CATEGORY_LAUNCHER)
          component = ComponentName(match.candidate.packageName, match.candidate.activityName)
        }
    return match.candidate to launchIntent
  }
}
