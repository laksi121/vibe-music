package com.example.vibemusic

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/**
 * Модель одного аудиофайла, найденного на телефоне через MediaStore.
 */
data class AudioTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val contentUri: Uri
)

/**
 * Доступные темы оформления (как в нашем HTML-прототипе).
 */
enum class AppTheme(val label: String) {
    DARK("Тёмная"),
    LIGHT("Светлая"),
    MODERN("Современная")
}

data class Palette(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val text: Color,
    val muted: Color,
    val accent: Color
)

fun paletteFor(theme: AppTheme): Palette = when (theme) {
    AppTheme.DARK -> Palette(
        bg = Color(0xFF020617),
        surface = Color(0xFF0F172A),
        surface2 = Color(0xFF1E293B),
        text = Color(0xFFF8FAFC),
        muted = Color(0xFF94A3B8),
        accent = Color(0xFF10B981)
    )
    AppTheme.LIGHT -> Palette(
        bg = Color(0xFFF1F5F9),
        surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFE2E8F0),
        text = Color(0xFF0F172A),
        muted = Color(0xFF64748B),
        accent = Color(0xFF059669)
    )
    AppTheme.MODERN -> Palette(
        bg = Color(0xFF0C061D),
        surface = Color(0xFF1E123C),
        surface2 = Color(0xFF3B1E6D),
        text = Color(0xFFF5F3FF),
        muted = Color(0xFFC4B5FD),
        accent = Color(0xFFEC4899)
    )
}

/**
 * Сканирует память телефона и возвращает список всех найденных песен.
 */
fun scanDeviceMusic(context: Context): List<AudioTrack> {
    val result = mutableListOf<AudioTrack>()
    val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    } else {
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    }

    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.DURATION
    )

    val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
    val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

    try {
        context.contentResolver.query(
            collection,
            projection,
            selection,
            null,
            sortOrder
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val title = cursor.getString(titleCol) ?: "Без названия"
                val artist = cursor.getString(artistCol) ?: "Неизвестный исполнитель"
                val duration = cursor.getLong(durationCol)
                val uri = ContentUris.withAppendedId(collection, id)
                if (duration > 5000) { // пропускаем короткие системные звуки
                    result.add(AudioTrack(id, title, artist, duration, uri))
                }
            }
        }
    } catch (_: Exception) {
        // Если нет доступа или произошла ошибка чтения, возвращаем то, что успели найти
    }
    return result
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val m = totalSec / 60
    val s = totalSec % 60
    return "$m:${if (s < 10) "0" else ""}$s"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VibeMusicApp()
        }
    }
}

@Composable
fun VibeMusicApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vibe_music_prefs", Context.MODE_PRIVATE) }

    // Тема оформления
    var theme by remember {
        val saved = prefs.getString("theme", AppTheme.DARK.name) ?: AppTheme.DARK.name
        mutableStateOf(AppTheme.entries.find { it.name == saved } ?: AppTheme.DARK)
    }
    val p = paletteFor(theme)

    // Имя пользователя
    var userName by remember { mutableStateOf(prefs.getString("user_name", "") ?: "") }
    var showWelcome by remember { mutableStateOf(userName.isBlank()) }

    // Избранное (ID треков)
    var favorites by remember {
        val raw = prefs.getStringSet("favorites", emptySet()) ?: emptySet()
        mutableStateOf(raw.mapNotNull { it.toLongOrNull() }.toSet())
    }

    // История прослушиваний (последние треки)
    var historyIds by remember { mutableStateOf<List<Long>>(emptyList()) }

    // Список треков с телефона
    var tracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf("all") } // "all", "fav", "history"

    // Состояние плеера
    var currentTrack by remember { mutableStateOf<AudioTrack?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableStateOf(0L) }
    var showFullPlayer by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var isShuffle by remember { mutableStateOf(false) }
    var isRepeat by remember { mutableStateOf(false) }

    // MediaPlayer для реального воспроизведения аудио с телефона
    val mediaPlayer = remember { MediaPlayer() }

    // Освобождаем MediaPlayer при закрытии приложения
    DisposableEffect(Unit) {
        onDispose {
            try {
                mediaPlayer.release()
            } catch (_: Exception) {}
        }
    }

    // Функция запуска трека
    fun playTrack(track: AudioTrack) {
        try {
            mediaPlayer.reset()
            mediaPlayer.setDataSource(context, track.contentUri)
            mediaPlayer.prepare()
            mediaPlayer.start()
            currentTrack = track
            isPlaying = true
            positionMs = 0L
            historyIds = (listOf(track.id) + historyIds.filter { it != track.id }).take(20)
        } catch (_: Exception) {
            isPlaying = false
        }
    }

    fun togglePlayPause() {
        val track = currentTrack ?: return
        try {
            if (isPlaying) {
                mediaPlayer.pause()
                isPlaying = false
            } else {
                if (mediaPlayer.duration > 0) {
                    mediaPlayer.start()
                    isPlaying = true
                } else {
                    playTrack(track)
                }
            }
        } catch (_: Exception) {}
    }

    fun playNext() {
        if (tracks.isEmpty()) return
        val next = if (isShuffle && tracks.size > 1) {
            tracks.random()
        } else {
            val idx = tracks.indexOfFirst { it.id == currentTrack?.id }
            tracks[(idx + 1) % tracks.size]
        }
        playTrack(next)
    }

    fun playPrev() {
        if (tracks.isEmpty()) return
        if (positionMs > 3000) {
            try {
                mediaPlayer.seekTo(0)
                positionMs = 0L
            } catch (_: Exception) {}
            return
        }
        val idx = tracks.indexOfFirst { it.id == currentTrack?.id }
        val prevIdx = if (idx <= 0) tracks.lastIndex else idx - 1
        playTrack(tracks[prevIdx])
    }

    // Автоматический переход к следующему треку
    LaunchedEffect(isPlaying, currentTrack, isRepeat, isShuffle) {
        mediaPlayer.setOnCompletionListener {
            if (isRepeat && currentTrack != null) {
                playTrack(currentTrack!!)
            } else {
                playNext()
            }
        }
        while (isPlaying) {
            try {
                positionMs = mediaPlayer.currentPosition.toLong()
            } catch (_: Exception) {}
            delay(400)
        }
    }

    // Разрешение на доступ к музыке
    val permissionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, permissionName) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (granted) {
            tracks = scanDeviceMusic(context)
        }
    }

    // Сканируем при запуске, если разрешение уже есть
    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            tracks = scanDeviceMusic(context)
        }
    }

    // Фильтрация списка
    val displayedTracks = remember(tracks, searchQuery, activeFilter, favorites, historyIds) {
        val base = when (activeFilter) {
            "fav" -> tracks.filter { favorites.contains(it.id) }
            "history" -> historyIds.mapNotNull { id -> tracks.find { it.id == id } }
            else -> tracks
        }
        if (searchQuery.isBlank()) base
        else base.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    // --- ОСНОВНОЙ ЭКРАН ---
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Шапка
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Vibe Music",
                        color = p.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (userName.isNotBlank()) {
                        Text(
                            text = "Привет, $userName!",
                            color = p.muted,
                            fontSize = 12.sp
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Кнопка Недавние
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (activeFilter == "history") p.accent.copy(alpha = 0.2f) else p.surface)
                            .clickable {
                                activeFilter = if (activeFilter == "history") "all" else "history"
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("🕒", fontSize = 16.sp)
                    }
                    // Кнопка Избранное
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (activeFilter == "fav") Color(0x33EF4444) else p.surface)
                            .clickable {
                                activeFilter = if (activeFilter == "fav") "all" else "fav"
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (activeFilter == "fav") "❤️" else "🤍", fontSize = 16.sp)
                    }
                    // Кнопка Настройки
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.surface)
                            .clickable { showSettings = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("⚙️", fontSize = 16.sp)
                    }
                }
            }

            // Поиск
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Поиск трека или исполнителя...", color = p.muted) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = p.accent,
                    unfocusedBorderColor = p.surface2,
                    focusedTextColor = p.text,
                    unfocusedTextColor = p.text,
                    focusedContainerColor = p.surface,
                    unfocusedContainerColor = p.surface
                )
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Если нет разрешения — просим доступ к аудиофайлам
            if (!hasPermission) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(p.surface)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("🎵", fontSize = 42.sp)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Разреши доступ к музыке",
                            color = p.text,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Vibe Music сам найдёт все треки на твоём телефоне",
                            color = p.muted,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Button(
                            onClick = { permissionLauncher.launch(permissionName) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = p.accent,
                                contentColor = p.bg
                            ),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Разрешить", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                // Заголовок списка + кнопка Сканировать
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when (activeFilter) {
                            "fav" -> "ИЗБРАННОЕ (${displayedTracks.size})"
                            "history" -> "НЕДАВНИЕ (${displayedTracks.size})"
                            else -> "МУЗЫКА НА ТЕЛЕФОНЕ (${displayedTracks.size})"
                        },
                        color = p.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "↻ Сканировать",
                        color = p.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            tracks = scanDeviceMusic(context)
                        }
                    )
                }

                // Список треков
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 8.dp,
                        bottom = if (currentTrack != null) 96.dp else 20.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(displayedTracks, key = { it.id }) { track ->
                        val isCurrent = track.id == currentTrack?.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (isCurrent) p.accent.copy(alpha = 0.14f) else p.surface)
                                .clickable {
                                    if (isCurrent) togglePlayPause() else playTrack(track)
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(p.accent, Color(0xFF6366F1))
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(if (isCurrent && isPlaying) "🔊" else "🎵", fontSize = 20.sp)
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    color = p.text,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist,
                                    color = p.muted,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = formatMs(track.durationMs),
                                color = p.muted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }

        // Мини-плеер внизу экрана
        currentTrack?.let { track ->
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(p.surface)
                    .clickable { showFullPlayer = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Text("🎧", fontSize = 20.sp)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = p.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist,
                        color = p.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { togglePlayPause() }) {
                    Text(if (isPlaying) "❚❚" else "▶", color = p.accent, fontSize = 18.sp)
                }
                IconButton(onClick = { playNext() }) {
                    Text("⏭", color = p.text, fontSize = 18.sp)
                }
            }
        }

        // Полноэкранный плеер
        if (showFullPlayer && currentTrack != null) {
            val track = currentTrack!!
            val isFav = favorites.contains(track.id)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(p.bg)
                    .padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "⌄",
                            color = p.text,
                            fontSize = 26.sp,
                            modifier = Modifier.clickable { showFullPlayer = false }
                        )
                        Text(
                            text = "СЕЙЧАС ИГРАЕТ",
                            color = p.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.width(24.dp))
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(32.dp))
                            .background(
                                Brush.linearGradient(listOf(p.accent, Color(0xFF4F46E5)))
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("🎧", fontSize = 96.sp)
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    color = p.text,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist,
                                    color = p.muted,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (isFav) "❤️" else "🤍",
                                fontSize = 26.sp,
                                modifier = Modifier
                                    .padding(start = 12.dp)
                                    .clickable {
                                        val updated = if (isFav) favorites - track.id else favorites + track.id
                                        favorites = updated
                                        prefs.edit()
                                            .putStringSet("favorites", updated.map { it.toString() }.toSet())
                                            .apply()
                                    }
                            )
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        Slider(
                            value = positionMs.toFloat().coerceIn(0f, track.durationMs.toFloat().coerceAtLeast(1f)),
                            onValueChange = { newPos ->
                                positionMs = newPos.toLong()
                                try {
                                    mediaPlayer.seekTo(newPos.toInt())
                                } catch (_: Exception) {}
                            },
                            valueRange = 0f..track.durationMs.toFloat().coerceAtLeast(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = p.accent,
                                activeTrackColor = p.accent
                            )
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(formatMs(positionMs), color = p.muted, fontSize = 12.sp)
                            Text(formatMs(track.durationMs), color = p.muted, fontSize = 12.sp)
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "⇄",
                                color = if (isShuffle) p.accent else p.muted,
                                fontSize = 24.sp,
                                modifier = Modifier.clickable { isShuffle = !isShuffle }
                            )
                            Text(
                                text = "⏮",
                                color = p.text,
                                fontSize = 28.sp,
                                modifier = Modifier.clickable { playPrev() }
                            )
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(p.accent)
                                    .clickable { togglePlayPause() },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isPlaying) "❚❚" else "▶",
                                    color = p.bg,
                                    fontSize = 28.sp
                                )
                            }
                            Text(
                                text = "⏭",
                                color = p.text,
                                fontSize = 28.sp,
                                modifier = Modifier.clickable { playNext() }
                            )
                            Text(
                                text = "↻",
                                color = if (isRepeat) p.accent else p.muted,
                                fontSize = 24.sp,
                                modifier = Modifier.clickable { isRepeat = !isRepeat }
                            )
                        }
                    }
                }
            }
        }

        // Окно настроек (выбор темы + смена имени)
        if (showSettings) {
            AlertDialog(
                onDismissRequest = { showSettings = false },
                containerColor = p.surface,
                title = { Text("Настройки", color = p.text, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Тема оформления", color = p.muted, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppTheme.entries.forEach { t ->
                                val selected = t == theme
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) p.accent else p.surface2)
                                        .clickable {
                                            theme = t
                                            prefs.edit().putString("theme", t.name).apply()
                                        }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = t.label,
                                        color = if (selected) p.bg else p.text,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        TextButton(onClick = {
                            showSettings = false
                            showWelcome = true
                        }) {
                            Text("👤 Сменить имя ($userName)", color = p.text)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSettings = false }) {
                        Text("Готово", color = p.accent)
                    }
                }
            )
        }

        // Окно приветствия при первом входе
        if (showWelcome) {
            var inputName by remember { mutableStateOf(userName) }
            AlertDialog(
                onDismissRequest = {},
                containerColor = p.surface,
                title = { Text("Добро пожаловать!", color = p.text, fontWeight = FontWeight.Bold) },
                text = {
                    Column {
                        Text("Как к тебе обращаться в Vibe Music?", color = p.muted, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = inputName,
                            onValueChange = { inputName = it },
                            singleLine = true,
                            placeholder = { Text("Введи своё имя", color = p.muted) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = p.accent,
                                focusedTextColor = p.text,
                                unfocusedTextColor = p.text
                            )
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val trimmed = inputName.trim()
                            if (trimmed.isNotEmpty()) {
                                userName = trimmed
                                prefs.edit().putString("user_name", trimmed).apply()
                                showWelcome = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = p.accent,
                            contentColor = p.bg
                        )
                    ) {
                        Text("Войти", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    }
}
