/*
 * Copyright (C) 2024 hstr0100
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.brlns.gdownloader.downloader;

import jakarta.annotation.Nullable;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.JFileChooser;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import net.brlns.gdownloader.GDownloader;
import net.brlns.gdownloader.downloader.enums.*;
import net.brlns.gdownloader.downloader.impl.YtDlpDownloader;
import net.brlns.gdownloader.downloader.structs.MediaInfo;
import net.brlns.gdownloader.event.EventDispatcher;
import net.brlns.gdownloader.event.EventDispatcher.LambdaHandler;
import net.brlns.gdownloader.filters.AbstractUrlFilter;
import net.brlns.gdownloader.filters.GenericFilter;
import net.brlns.gdownloader.filters.YoutubePlaylistFilter;
import net.brlns.gdownloader.persistence.EntityFingerprint;
import net.brlns.gdownloader.persistence.ICheckpointable;
import net.brlns.gdownloader.persistence.PersistenceManager;
import net.brlns.gdownloader.persistence.entity.QueueEntryEntity;
import net.brlns.gdownloader.settings.enums.*;
import net.brlns.gdownloader.ui.mediacard.MediaCard;
import net.brlns.gdownloader.ui.menu.*;
import net.brlns.gdownloader.ui.message.Message;
import net.brlns.gdownloader.ui.message.MessageTypeEnum;
import net.brlns.gdownloader.ui.message.ToastMessenger;
import net.brlns.gdownloader.util.CancelHook;
import net.brlns.gdownloader.util.DirectoryUtils;
import net.brlns.gdownloader.util.ImageUtils;
import net.brlns.gdownloader.util.StringUtils;
import net.brlns.gdownloader.util.URLThumbnailLoader;
import net.brlns.gdownloader.util.URLUtils;
import net.brlns.gdownloader.util.collection.ConcurrentLinkedHashMap;
import net.brlns.gdownloader.util.collection.ConcurrentLinkedHashSet;

import static net.brlns.gdownloader.downloader.enums.DownloadStatusEnum.*;
import static net.brlns.gdownloader.downloader.enums.QueueCategoryEnum.COMPLETED;
import static net.brlns.gdownloader.downloader.enums.QueueCategoryEnum.FAILED;
import static net.brlns.gdownloader.downloader.enums.QueueCategoryEnum.QUEUED;
import static net.brlns.gdownloader.lang.Language.*;
import static net.brlns.gdownloader.util.FileUtils.isFileType;
import static net.brlns.gdownloader.util.FileUtils.isMimeType;
import static net.brlns.gdownloader.util.StringUtils.notNullOrEmpty;
import static net.brlns.gdownloader.util.StringUtils.nullOrEmpty;

/**
 * @author Gabriel / hstr0100 / vertx010
 */
@Slf4j
@Getter
@EqualsAndHashCode
@ToString
public class QueueEntry implements ICheckpointable<Long> {

    private final GDownloader main;

    private final MediaCard mediaCard;
    private final String filterId;
    private final AbstractUrlFilter originalFilter;
    private final String originalUrl;
    private final String url;
    private final long downloadId;
    private final AtomicReference<List<AbstractDownloader>> downloaders;

    private final List<DownloaderIdEnum> downloaderBlacklist = new CopyOnWriteArrayList<>();

    private final AtomicReference<DownloaderIdEnum> forcedDownloader
        = new AtomicReference<>(null);

    @Setter
    private QueueSortOrderEnum temporarySortOrder = QueueSortOrderEnum.NATURAL;

    @Setter
    private Long currentSequence;

    @Setter
    private volatile DownloaderIdEnum currentDownloader;

    private volatile DownloadTypeEnum currentDownloadType;

    private volatile QueueCategoryEnum currentQueueCategory;

    private DownloadPriorityEnum downloadPriority
        = DownloadPriorityEnum.NORMAL;

    private volatile DownloadStatusEnum downloadStatus;
    private volatile String lastStatusMessage;

    private final AtomicBoolean downloadStarted = new AtomicBoolean(false);
    private final AtomicBoolean downloadSkipped = new AtomicBoolean(false);

    private final AtomicBoolean rateLimitDetected = new AtomicBoolean(false);

    private final CancelHook cancelHook = new CancelHook();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean queried = new AtomicBoolean(false);
    private final AtomicInteger retryCounter = new AtomicInteger();

    private final AtomicLong scheduledResumeAtMillis = new AtomicLong(0);
    private final AtomicReference<String> scheduledReason = new AtomicReference<>("");
    private final AtomicInteger scheduledRetryCounter = new AtomicInteger();
    private final AtomicLong lastDisplayedScheduledSeconds = new AtomicLong(-1);

    @Setter
    private File tmpDirectory;
    private final Set<File> finalMediaFiles = ConcurrentHashMap.newKeySet();

    @Setter
    private Process process;

    private final AtomicBoolean mediaInfoLoaded = new AtomicBoolean(false);
    private final AtomicReference<Optional<MediaInfo>> optionalMediaInfo
        = new AtomicReference<>(Optional.empty());

    private final AtomicBoolean recordedInHistory = new AtomicBoolean(false);

    private final AtomicBoolean isPlaylist = new AtomicBoolean(false);

    private final List<String> _thumbnailUrls = new CopyOnWriteArrayList<>();
    private final List<String> _lastCommandLine = new CopyOnWriteArrayList<>();

    private final ConcurrentLinkedHashSet<String> _errorLog = new ConcurrentLinkedHashSet<>();
    private final ConcurrentLinkedHashSet<String> _downloadLog = new ConcurrentLinkedHashSet<>();

    private final Map<String, LocalDateTime> _playlistItemUploadTimes = new ConcurrentHashMap<>();

    private final AtomicBoolean thumbnailUrlsLoaded = new AtomicBoolean(false);
    private final AtomicBoolean lastCommandLineLoaded = new AtomicBoolean(false);
    private final AtomicBoolean errorLogLoaded = new AtomicBoolean(false);
    private final AtomicBoolean downloadLogLoaded = new AtomicBoolean(false);
    private final AtomicBoolean playlistItemUploadTimesLoaded = new AtomicBoolean(false);

    private final AtomicBoolean labelNeedsRefresh = new AtomicBoolean(false);

    private final Map<String, IMenuEntry> rightClickMenu = new ConcurrentLinkedHashMap<>();

    private final AtomicReference<LambdaHandler<DownloadManager>> startButtonEventHandler
        = new AtomicReference<>();

    private final AtomicBoolean startedFromQueueProcessor = new AtomicBoolean(false);

    private final AtomicReference<String> forcedFormatId = new AtomicReference<>(null);

    private final AtomicReference<String> customDownloadDirectory = new AtomicReference<>(null);

    private final Queue<String> pendingFormatQueue = new ConcurrentLinkedQueue<>();
    private final Set<String> uniquePendingFormats = ConcurrentHashMap.newKeySet();

    public QueueEntry(GDownloader mainIn, MediaCard mediaCardIn, String filterIdIn,
        AbstractUrlFilter originalFilterIn, String originalUrlIn, String urlIn,
        long downloadIdIn, List<AbstractDownloader> downloadersIn) {
        main = mainIn;
        mediaCard = mediaCardIn;
        filterId = filterIdIn;
        originalFilter = originalFilterIn;
        originalUrl = originalUrlIn;
        url = urlIn;
        downloadId = downloadIdIn;
        downloaders = new AtomicReference<>(downloadersIn);

        mediaCard.setUrlHint(url);

        if (originalFilter instanceof YoutubePlaylistFilter) {
            setPlaylist(true);
        }
    }

    public AbstractUrlFilter getFilter() {
        return main.getConfig().getUrlFilterById(filterId).orElse(originalFilter);
    }

    public void openUrl() {
        main.openUrlInBrowser(originalUrl);
    }

    public void dispose(CloseReasonEnum closeReason) {
        main.getGuiManager().getMediaCardManager()
            .removeMediaCard(mediaCard.getId(), closeReason);
    }

    public void tryOpenMediaFiles() {
        if (play(VideoContainerEnum.class)
            || play(AudioContainerEnum.class)
            || play(ImageContainerEnum.class)) {
            return;
        }

        for (File file : finalMediaFiles) {
            if (file.isDirectory()) {
                main.open(file);
                return;
            }
        }

        main.openDownloadsDirectory();
    }

    private <T extends Enum<T> & IContainerEnum> boolean play(Class<T> container) {
        return play(container, true);
    }

    private <T extends Enum<T> & IContainerEnum> boolean play(
        Class<T> container, boolean canOpenPlaylist) {
        List<File> matchingFiles = new ArrayList<>();

        for (File file : finalMediaFiles) {
            if (file.isFile() && isMediaType(file, container)) {
                matchingFiles.add(file);
            }
        }

        if (!matchingFiles.isEmpty()) {
            if (matchingFiles.size() > 1 && canOpenPlaylist) {
                main.openPlaylist(matchingFiles);
            } else {
                main.open(matchingFiles.get(0));
            }

            return true;
        }

        return false;
    }

    private <T extends Enum<T> & IContainerEnum> boolean isMediaType(File file, Class<T> enumClass) {
        for (T container : enumClass.getEnumConstants()) {
            if (isFileType(file, ((IContainerEnum)container).getValue())) {
                return true;
            }

            if (isMimeType(file, ((IContainerEnum)container).getMimeTypePrefix())) {
                return true;
            }
        }

        return false;
    }

    public void openThumbnail(BufferedImage image) {
        File file = ImageUtils.writeImageToTempFile(image);
        if (file != null) {
            main.open(file);
        }
    }

    public void setStartButtonEventHandler(LambdaHandler<DownloadManager> handler) {
        startButtonEventHandler.set(handler);
    }

    @Nullable
    public String getForcedFormatId() {
        return forcedFormatId.get();
    }

    public void setForcedFormatId(@Nullable String formatId) {
        forcedFormatId.set(formatId);
    }

    @Nullable
    public String getCustomDownloadDirectory() {
        return customDownloadDirectory.get();
    }

    public boolean hasCustomDownloadDirectory() {
        return notNullOrEmpty(getCustomDownloadDirectory());
    }

    public void setCustomDownloadDirectory(@Nullable String downloadDirectory) {
        customDownloadDirectory.set(downloadDirectory);
    }

    public boolean queueFormatForDownload(String formatId) {
        if (uniquePendingFormats.add(formatId)) {
            pendingFormatQueue.add(formatId);

            return true;
        }

        return false;
    }

    public boolean dequeueFormat(String formatId) {
        if (uniquePendingFormats.remove(formatId)) {
            pendingFormatQueue.remove(formatId);
            return true;
        }

        return false;
    }

    @Nullable
    public String pollNextQueuedFormat() {
        String formatId = pendingFormatQueue.poll();
        if (formatId != null) {
            uniquePendingFormats.remove(formatId);
        }

        return formatId;
    }

    public boolean hasQueuedFormats() {
        return !pendingFormatQueue.isEmpty();
    }

    public int getQueuedFormatCount() {
        return uniquePendingFormats.size();
    }

    public List<String> snapshotPendingFormats() {
        return new ArrayList<>(pendingFormatQueue);
    }

    public void recreateQueueEntry() {
        dispose(CloseReasonEnum.MANUAL);

        main.getDownloadManager().captureUrl(url, true);
    }

    @Nullable
    public DownloaderIdEnum getForcedDownloader() {
        return forcedDownloader.get();
    }

    public void setForcedDownloader(DownloaderIdEnum downloaderId) {
        forcedDownloader.set(downloaderId);
    }

    public void resetDownloaderBlacklist() {
        downloaderBlacklist.clear();
    }

    public void unblackListDownloader(DownloaderIdEnum downloaderId) {
        downloaderBlacklist.removeIf(id -> id == downloaderId);
    }

    public List<AbstractDownloader> getDownloaders() {
        return downloaders.get();
    }

    public void setDownloaders(List<AbstractDownloader> newDownloaders) {
        downloaders.set(List.copyOf(newDownloaders));
    }

    public boolean isDownloaderBlacklisted(DownloaderIdEnum downloaderId) {
        return downloaderBlacklist.contains(downloaderId);
    }

    public void blackListDownloader(DownloaderIdEnum downloaderId) {
        downloaderBlacklist.add(downloaderId);
    }

    public void deleteMediaFiles() {
        boolean success = false;

        for (File file : finalMediaFiles) {
            try {
                if (file.isFile() && Files.deleteIfExists(file.toPath())) {
                    success = true;
                }
            } catch (IOException e) {
                GDownloader.handleException(e);
            }
        }

        for (File file : finalMediaFiles) {
            try {
                if (file.isDirectory() && Files.deleteIfExists(file.toPath())) {
                    success = true;
                }
            } catch (DirectoryNotEmptyException e) {
                log.warn("Directory {} is not empty, ignoring...", file);
            } catch (IOException e) {
                GDownloader.handleException(e);
            }
        }

        finalMediaFiles.clear();

        ToastMessenger.show(Message.builder()
            .message(success
                ? "gui.delete_files.deleted"
                : "gui.delete_files.no_files")
            .durationMillis(3000)
            .messageType(MessageTypeEnum.INFO)
            .discardDuplicates(true)
            .build());
    }

    public boolean isRunning() {
        return running.get();
    }

    public void cleanDirectories() {
        if (tmpDirectory != null && tmpDirectory.exists()) {
            DirectoryUtils.deleteRecursively(tmpDirectory.toPath());
        }
    }

    public void close(CloseReasonEnum reason) {
        cancelHook.set(true);

        LambdaHandler<DownloadManager> startHandler = startButtonEventHandler.getAndSet(null);
        if (startHandler != null) {
            EventDispatcher.unregister(startHandler);
        }

        if (process != null) {
            process.destroy();
        }

        if (reason != CloseReasonEnum.SHUTDOWN) {
            cleanDirectories();
        }
    }

    public void resetForRestart() {
        downloadStarted.set(false);
        cancelHook.set(false);
        process = null;
        rateLimitDetected.set(false);
    }

    public void markRateLimited() {
        rateLimitDetected.set(true);
    }

    public void resetRetryCounter() {
        retryCounter.set(0);
    }

    public void scheduleRetryLater(long resumeAtMillis, String reason) {
        scheduledResumeAtMillis.set(resumeAtMillis);
        scheduledReason.set(reason);
        lastDisplayedScheduledSeconds.set(-1);
    }

    public void clearSchedule() {
        scheduledResumeAtMillis.set(0);
        scheduledReason.set("");
        lastDisplayedScheduledSeconds.set(-1);
    }

    public boolean isScheduled() {
        return scheduledResumeAtMillis.get() > 0;
    }

    public void resetScheduledRetryCounter() {
        scheduledRetryCounter.set(0);
    }

    public void markQueried() {
        queried.set(true);
    }

    public void setCurrentDownloadType(DownloadTypeEnum typeIn) {
        currentDownloadType = typeIn;

        mediaCard.setPlaceholderIcon(typeIn);
    }

    public void setCurrentQueueCategory(QueueCategoryEnum categoryIn) {
        currentQueueCategory = categoryIn;

        mediaCard.setCategory(categoryIn);

        main.getGuiManager().getMediaCardManager().onMediaCardCategoryChanged();
    }

    public void setDownloadPriority(DownloadPriorityEnum priorityIn) {
        downloadPriority = priorityIn;

        mediaCard.setPriorityIcon(priorityIn);
    }

    public boolean isSkipped() {
        return downloadSkipped.get();
    }

    public void setSkipped(boolean skip) {
        downloadSkipped.set(skip);

        updateExtraRightClickOptions();
    }

    @Nullable
    public BufferedImage getValidFullResThumbnail() {
        return getThumbnailUrls().stream()
            .map(URLThumbnailLoader::tryLoadThumbnailFull)
            .filter(Optional::isPresent)
            .map(Optional::get)
            .findFirst()
            .orElse(null);
    }

    public void updateStatusQuiet(DownloadStatusEnum status, String text) {
        if (!text.isEmpty()) {
            lastStatusMessage = text;

            String rawUrlTitle = url.replace("https://", "").replace("www.", "");

            mediaCard.setLabel(originalFilter.getDisplayName(), rawUrlTitle, text);
            mediaCard.setTooltip(text);
        }

        labelNeedsRefresh.set(true);

        updateStatus(status);
    }

    public void refreshLabelIfNeeded() {
        if (labelNeedsRefresh.compareAndSet(true, false)) {
            updateStatus(downloadStatus, lastStatusMessage, false);
        }
    }

    public void refreshStatusDisplay() {
        DownloadStatusEnum status = downloadStatus;
        String message = lastStatusMessage;

        if (status != null && notNullOrEmpty(message)) {
            updateStatus(status, message, false);
        }
    }

    private Optional<PersistenceManager> getPersistence() {
        PersistenceManager persistence = main.getPersistenceManager();

        return Optional.ofNullable(persistence.isInitialized() ? persistence : null);
    }

    @Nullable
    public MediaInfo getMediaInfo() {
        if (mediaInfoLoaded.compareAndSet(false, true)) {
            getPersistence().ifPresent(persistence -> persistence.getMediaInfos().getById(downloadId)
                .ifPresent(entity -> {
                    MediaInfo mediaInfo = MediaInfo.fromEntity(entity);
                    optionalMediaInfo.set(Optional.of(mediaInfo));

                    String base64 = mediaInfo.getBase64EncodedThumbnail();
                    if (base64 != null && !base64.isEmpty()) {
                        BufferedImage img = ImageUtils.base64ToBufferedImage(base64);
                        if (img != null) {
                            mediaCard.setThumbnailAndDuration(img, mediaInfo.getDuration());
                            mediaCard.setLive(mediaInfo.isCurrentlyLive());
                        }
                    }
                }));
        }

        return optionalMediaInfo.get().orElse(null);
    }

    public List<String> getThumbnailUrls() {
        if (thumbnailUrlsLoaded.compareAndSet(false, true)) {
            getPersistence().ifPresent(persistence -> {
                List<String> urls = persistence.getQueueEntries()
                    .loadThumbnailUrls(downloadId);

                _thumbnailUrls.clear();
                _thumbnailUrls.addAll(urls);
            });
        }

        return _thumbnailUrls;
    }

    public List<String> getLastCommandLine() {
        if (lastCommandLineLoaded.compareAndSet(false, true)) {
            getPersistence().ifPresent(persistence -> {
                List<String> lines = persistence.getQueueEntries()
                    .loadLastCommandLine(downloadId);

                _lastCommandLine.clear();
                _lastCommandLine.addAll(lines);
            });
        }

        return _lastCommandLine;
    }

    public ConcurrentLinkedHashSet<String> getErrorLog() {
        if (errorLogLoaded.compareAndSet(false, true)) {
            getPersistence().ifPresent(persistence -> {
                List<String> logs = persistence.getQueueEntries()
                    .loadErrorLog(downloadId);

                _errorLog.clear();
                _errorLog.addAll(logs);
            });
        }

        return _errorLog;
    }

    public ConcurrentLinkedHashSet<String> getDownloadLog() {
        if (downloadLogLoaded.compareAndSet(false, true)) {
            getPersistence().ifPresent(persistence -> {
                List<String> logs = persistence.getQueueEntries()
                    .loadDownloadLog(downloadId);

                _downloadLog.clear();
                _downloadLog.addAll(logs);
            });
        }

        return _downloadLog;
    }

    public Map<String, LocalDateTime> getPlaylistItemUploadTimes() {
        if (playlistItemUploadTimesLoaded.compareAndSet(false, true)) {
            getPersistence().ifPresent(persistence -> {
                Map<String, LocalDateTime> times = persistence.getQueueEntries()
                    .loadPlaylistItemUploadTimes(downloadId);

                _playlistItemUploadTimes.putAll(times);
            });
        }

        return _playlistItemUploadTimes;
    }

    @Nullable
    public LocalDateTime getUploadTime() {
        MediaInfo mediaInfo = getMediaInfo();
        if (mediaInfo == null) {
            return null;
        }

        LocalDateTime localDateTime = mediaInfo.getUploadDateAsLocalDateTime();
        if (localDateTime != null) {
            return localDateTime;
        }

        LocalDate localDate = mediaInfo.getUploadDateAsLocalDate();
        if (localDate != null) {
            return localDate.atStartOfDay();
        }

        return null;
    }

    public boolean isPlaylist() {
        return isPlaylist.get();
    }

    public void setPlaylist(boolean playlist) {
        isPlaylist.set(playlist);
    }

    public void setMediaInfo(MediaInfo mediaInfo) {
        optionalMediaInfo.set(Optional.of(mediaInfo));
        mediaInfoLoaded.set(true);

        main.getDownloadManager().requestLiveSort();

        mediaCard.setLive(mediaInfo.isCurrentlyLive());

        markQueried();

        if (notNullOrEmpty(mediaInfo.getTitle())) {
            logOutput("Title: " + mediaInfo.getTitle());
        }

        if (notNullOrEmpty(mediaInfo.getPlaylistTitle())) {
            logOutput("Playlist Title: " + mediaInfo.getPlaylistTitle());
            setPlaylist(true);
        }

        if (nullOrEmpty(mediaInfo.getHostDisplayName())) {
            String displayName = Optional.ofNullable(
                originalFilter.getClass() == GenericFilter.class
                ? URLUtils.getHostName(url)
                : originalFilter.getDisplayName()
            ).map(host -> notNullOrEmpty(mediaInfo.getExtractorKey())
                ? host + " [" + mediaInfo.getExtractorKey() + "]"
                : host
            ).orElse(notNullOrEmpty(mediaInfo.getExtractorKey())
                ? mediaInfo.getExtractorKey()
                : null
            );

            Optional.ofNullable(displayName).ifPresent(mediaInfo::setHostDisplayName);
        }

        String base64encoded = mediaInfo.getBase64EncodedThumbnail();

        Optional.ofNullable(ImageUtils.base64ToBufferedImage(base64encoded))
            .or(()
                -> mediaInfo.supportedThumbnails()
                .limit(5)
                .map(URLThumbnailLoader::tryLoadThumbnailCropped)
                .flatMap(Optional::stream)
                .findFirst())
            .or(()
                -> Optional.ofNullable(mediaInfo.getFallbackThumbnailImage())
                .map(favicon -> ImageUtils.padWithTransparentBorder(favicon, 10)))
            .ifPresentOrElse(
                img -> {
                    // Downscale thumbnails to save space and resources, we don't need the full resolution here.
                    BufferedImage downscaledImage = ImageUtils.downscaleImage(img, 240);

                    if (nullOrEmpty(base64encoded)) {
                        mediaInfo.setBase64EncodedThumbnail(
                            ImageUtils.bufferedImageToBase64(downscaledImage)
                        );
                    }

                    mediaCard.setThumbnailAndDuration(downscaledImage, mediaInfo.getDuration());
                },
                () -> {
                    if (log.isDebugEnabled()) {
                        log.error("Failed to load a valid thumbnail");
                    }
                }
            );

        List<String> thumbnailUrls = getThumbnailUrls();
        mediaInfo.bestThumbnails().forEach(thumbnailUrls::add);

        getPersistence().ifPresent(persistence -> {
            if (!getCancelHook().get()) {
                persistence.getMediaInfos().addMediaInfo(mediaInfo.toEntity(getDownloadId()));
            }
        });
    }

    public String getTitle() {
        // Emojis won't render, but will successfully distort the layout.
        return StringUtils.removeEmojis(getRawTitle());
    }

    private String getRawTitle() {
        MediaInfo mediaInfo = getMediaInfo();
        if (mediaInfo != null) {
            // Give priority to playlist titles
            if (notNullOrEmpty(mediaInfo.getPlaylistTitle())) {
                return l10n("gui.playlist") + " " + mediaInfo.getPlaylistTitle();
            }

            if (notNullOrEmpty(mediaInfo.getTitle())) {
                return mediaInfo.getTitle();
            }
        }

        return url.replace("https://", "").replace("www.", "");
    }

    public long getExpectedSizeBytes() {
        MediaInfo mediaInfo = getMediaInfo();

        if (mediaInfo == null) {
            return 0L;
        }

        long size = mediaInfo.getFilesizeApprox();

        return size > 0 ? Math.min(size, 1L << 50) : 0L;
    }

    private Optional<String> getDisplaySize() {
        MediaInfo mediaInfo = getMediaInfo();
        if (mediaInfo != null) {
            long size = mediaInfo.getFilesizeApprox();

            // For this, we consider 0 as null.
            if (size > 0 && size < Long.MAX_VALUE) {
                return Optional.of(StringUtils.getHumanReadableFileSize(size));
            }
        }

        return Optional.empty();
    }

    public String getHostDisplayName() {
        MediaInfo mediaInfo = getMediaInfo();
        if (mediaInfo != null && notNullOrEmpty(mediaInfo.getHostDisplayName())) {
            return mediaInfo.getHostDisplayName();
        } else {
            return originalFilter.getDisplayName();
        }
    }

    public double getPerceivedPercentage() {
        QueueCategoryEnum category = getCurrentQueueCategory();
        if (category == null) {
            return -1d;
        }

        return switch (category) {
            case FAILED, COMPLETED ->
                100d;
            case QUEUED ->
                0d;
            default -> {
                if (getDownloadStatus() == DOWNLOADING || getDownloadStatus() == TRANSCODING) {
                    yield getMediaCard().getPercentage();
                } else {
                    yield 0d;// Consider all other statuses as zero
                }
            }
        };
    }

    public void updateStatus(DownloadStatusEnum status, String text) {
        updateStatus(status, text, true);
    }

    public void updateStatus(DownloadStatusEnum status, String text, boolean log) {
        if (!text.isEmpty()) {
            if (log) {
                logOutput(text);
            }

            lastStatusMessage = text;

            String topText = getHostDisplayName();

            if (status == DownloadStatusEnum.DOWNLOADING) {
                downloadStarted.set(true);
            }

            if (currentDownloader != null) {
                topText += " (" + currentDownloader.getDisplayName() + ")";
            }

            Optional<String> size = getDisplaySize();
            if (size.isPresent()) {
                topText += " (~" + size.get() + ")";
            }

            mediaCard.setLabel(topText, getTitle(), text);
            mediaCard.setTooltip(text);
        }

        updateStatus(status);
    }

    public void updateStatus(DownloadStatusEnum status) {
        if (status != downloadStatus) {
            downloadStatus = status;

            switch (status) {
                case QUERYING -> {
                    logOutput("Url: " + originalUrl);
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), Color.MAGENTA);
                }
                case PROCESSING, POST_PROCESSING, DEDUPLICATING -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), Color.ORANGE);
                }
                case WAITING -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), new Color(30, 136, 229));
                }
                case SCHEDULED -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), new Color(92, 107, 192));
                }
                case PREPARING, QUEUED, STOPPED -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), Color.GRAY);
                }
                case SKIPPED -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), new Color(61, 61, 61));
                }
                case DOWNLOADING, TRANSCODING -> {
                    if (mediaCard.getPercentage() >= 0) {
                        mediaCard.setPercentage(0);
                    }

                    mediaCard.setProgressBarTextAndColors(status.getDisplayName() + ": " + mediaCard.getPercentage() + "%",
                        new Color(255, 214, 0));
                }
                case RETRYING, STARTING -> {
                    mediaCard.setPercentage(0);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), new Color(255, 214, 0));
                }
                case COMPLETE -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), new Color(0, 200, 83));
                }
                case NO_METHOD, FAILED -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), Color.RED);
                }
                case SCANNING -> {
                    mediaCard.setPercentage(100);
                    mediaCard.setProgressBarTextAndColors(status.getDisplayName(), new Color(0, 188, 212));
                }
                default ->
                    throw new RuntimeException("Unhandled status: " + status);
            }
        } else if (status == DownloadStatusEnum.DOWNLOADING || status == DownloadStatusEnum.TRANSCODING) {
            mediaCard.setProgressBarText(status.getDisplayName() + ": " + mediaCard.getPercentage() + "%");
        }
    }

    public void setLastCommandLine(List<String> commandLineArguments) {
        setLastCommandLine(commandLineArguments, false);
    }

    public void setLastCommandLine(List<String> commandLineArguments, boolean shouldLog) {
        if (commandLineArguments.isEmpty()) {
            return;
        }

        List<String> lastCommandLine = getLastCommandLine();

        lastCommandLine.clear();
        lastCommandLine.addAll(commandLineArguments);

        if (shouldLog) {
            String builtCommandLine = StringUtils.escapeAndBuildCommandLine(lastCommandLine);
            logOutput("Command line: " + builtCommandLine);

            if (log.isDebugEnabled()) {
                log.debug("[Dispatch {}]: Type: {} Filter: {} CLI: {}",
                    downloadId,
                    currentDownloadType,
                    originalFilter.getDisplayName(),
                    builtCommandLine);
            }
        }

        updateExtraRightClickOptions();
    }

    public void logError(String output) {
        if (output.isEmpty()) {
            return;
        }

        ConcurrentLinkedHashSet<String> errorLog = getErrorLog();

        if (!errorLog.isEmpty()) {
            updateExtraRightClickOptions();
        }

        errorLog.remove(output);
        errorLog.add(output);// Re-add at the bottom
    }

    public void logOutput(String output) {
        if (output.isEmpty()) {
            return;
        }

        ConcurrentLinkedHashSet<String> downloadLog = getDownloadLog();

        if (!downloadLog.isEmpty()) {
            updateExtraRightClickOptions();
        }

        downloadLog.remove(output);
        downloadLog.add(output);
    }

    public void addRightClick(String key, Runnable runnable) {
        addRightClick(key, new RunnableMenuEntry(runnable));
    }

    public void addRightClick(String key, IMenuEntry entry) {
        rightClickMenu.put(key, entry);
    }

    public void addRightClick(Map<String, IMenuEntry> input) {
        rightClickMenu.putAll(input);
    }

    public void removeRightClick(String key) {
        rightClickMenu.remove(key);
    }

    public void clearRightClick() {
        rightClickMenu.clear();
    }

    protected void createDefaultRightClick(DownloadManager manager) {
        Map<String, IMenuEntry> menu = new LinkedHashMap<>();

        menu.put(l10n("gui.open_downloads_directory"),
            new SingleActionMenuEntry(() -> main.openDownloadsDirectory()));
        menu.put(l10n("gui.open_in_browser"),
            new RunnableMenuEntry(() -> openUrl()));
        menu.put(l10n("gui.copy_url"),
            new MultiActionMenuEntry<>(() -> originalUrl, (entries) -> {
                List<String> finalText = entries.stream()
                    .collect(Collectors.toList());

                main.getClipboardManager().copyTextToClipboard(finalText);
            }));
        menu.put(l10n("gui.refresh_metadata"),
            new MultiActionMenuEntry<>(() -> this, (entries) -> {
                for (QueueEntry entry : entries) {
                    manager.refreshMetadata(entry);
                }
            }));

        NestedMenuEntry downloadersSubmenu = new NestedMenuEntry();

        for (AbstractDownloader downloader : getDownloaders()) {
            DownloaderIdEnum downloaderId = downloader.getDownloaderId();
            downloadersSubmenu.put(
                downloaderId.getDisplayName(),
                new RunnableMenuEntry(() -> {
                    setForcedDownloader(downloaderId);
                    setCurrentDownloader(downloaderId);
                    manager.stopDownload(this, () -> {
                        manager.requeueEntry(this);
                    });
                })
            );
        }

        if (!downloadersSubmenu.isEmpty()) {
            menu.put(l10n("gui.download_with"),
                downloadersSubmenu);
        }

        clearRightClick();

        addRightClick(menu);

        updateMediaRightClickOptions();
        updateExtraRightClickOptions();
    }

    public void updateExtraRightClickOptions() {
        if (rightClickMenu.isEmpty()) {
            return;
        }

        DownloadManager manager = main.getDownloadManager();

        NestedMenuEntry extrasSubmenu = new NestedMenuEntry();

        if (mediaCard.getOnInfoClick() != null) {
            extrasSubmenu.put(l10n("gui.view_media_info"),
                new SingleActionMenuEntry(() -> mediaCard.getOnInfoClick().run()));
        }

        if (mediaCard.getOnFormatsClick() != null) {
            extrasSubmenu.put(l10n("gui.view_available_formats"),
                new SingleActionMenuEntry(() -> mediaCard.getOnFormatsClick().run()));
        }

        if (mediaCard.getThumbnailImage() != null) {
            extrasSubmenu.put(l10n("gui.view_thumbnail"),
                new RunnableMenuEntry(() -> {
                    BufferedImage thumbnailImage = getValidFullResThumbnail();
                    if (thumbnailImage != null) {
                        openThumbnail(thumbnailImage);
                    } else {
                        log.warn("Could not load a valid full resolution thumbnail.");
                        openThumbnail(mediaCard.getThumbnailImage());
                    }
                }));
        }

        List<String> lastCommandLine = getLastCommandLine();

        if (!lastCommandLine.isEmpty()) {
            extrasSubmenu.put(l10n("gui.copy_command_line"),
                constructCommandLineMenu(lastCommandLine));
        }

        ConcurrentLinkedHashSet<String> errorLog = getErrorLog();
        if (!errorLog.isEmpty()) {
            extrasSubmenu.put(l10n("gui.copy_error_log"),
                constructLogMenu(errorLog));
        }

        ConcurrentLinkedHashSet<String> downloadLog = getDownloadLog();
        if (!downloadLog.isEmpty()) {
            extrasSubmenu.put(l10n("gui.copy_download_log"),
                constructLogMenu(downloadLog));
        }

        extrasSubmenu.put(l10n("gui.recreate_entry"),
            new RunnableMenuEntry(() -> recreateQueueEntry()));

        extrasSubmenu.put(l10n("gui.remove_entry"),
            new RunnableMenuEntry(()
                -> dispose(CloseReasonEnum.MANUAL)));

        if (currentQueueCategory == QueueCategoryEnum.QUEUED
            || currentQueueCategory == QueueCategoryEnum.RUNNING
            || currentQueueCategory == QueueCategoryEnum.SCHEDULED) {
            boolean skipped = isSkipped();
            extrasSubmenu.put(skipped
                ? l10n("gui.skip.unskip_download")
                : l10n("gui.skip.skip_download"),
                new RunnableMenuEntry(()
                    -> manager.setSkipDownload(this, !skipped)));
        }

        if (!finalMediaFiles.isEmpty()) {
            extrasSubmenu.put(l10n("gui.delete_files_and_remove"),
                new RunnableMenuEntry(() -> {
                    deleteMediaFiles();
                    dispose(CloseReasonEnum.MANUAL);
                }));
        }

        if (isPlaylist() && !URLUtils.isSpotify(getUrl())) {
            YtDlpDownloader downloader = (YtDlpDownloader)main.getDownloadManager()
                .getDownloader(DownloaderIdEnum.YT_DLP);

            if (downloader != null) {
                extrasSubmenu.put(l10n("gui.convert_to_individual_downloads"),
                    new RunnableMenuEntry(() -> downloader.expandPlaylist(this)));
            }
        }

        if (currentQueueCategory == QueueCategoryEnum.QUEUED
            || currentQueueCategory == QueueCategoryEnum.RUNNING
            || currentQueueCategory == QueueCategoryEnum.SCHEDULED) {
            extrasSubmenu.put(hasCustomDownloadDirectory()
                ? l10n("gui.change_custom_download_directory")
                : l10n("gui.set_custom_download_directory"),
                new MultiActionMenuEntry<>(() -> this, (entries) -> {
                    JFileChooser fileChooser = new JFileChooser();
                    fileChooser.setDialogTitle(l10n("gui.set_custom_download_directory"));
                    fileChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);

                    String current = getCustomDownloadDirectory();
                    if (notNullOrEmpty(current)) {
                        File currentDir = new File(current);
                        if (currentDir.isDirectory()) {
                            fileChooser.setCurrentDirectory(currentDir);
                        }
                    }

                    int result = fileChooser.showOpenDialog(null);
                    if (result == JFileChooser.APPROVE_OPTION) {
                        String selectedPath = fileChooser.getSelectedFile().getAbsolutePath();

                        for (QueueEntry entry : entries) {
                            entry.setCustomDownloadDirectory(selectedPath);
                            entry.updateExtraRightClickOptions();
                        }
                    }

                    // TODO: toast notification.
                }));

            if (hasCustomDownloadDirectory()) {
                extrasSubmenu.put(l10n("gui.clear_custom_download_directory"),
                    new MultiActionMenuEntry<>(() -> this, (entries) -> {
                        for (QueueEntry entry : entries) {
                            entry.setCustomDownloadDirectory(null);
                            entry.updateExtraRightClickOptions();
                        }
                    }));
            }
        }

        if (!extrasSubmenu.isEmpty()) {
            addRightClick(l10n("gui.more_options") + ":",
                extrasSubmenu);
        }
    }

    public NestedMenuEntry getDownloadPriorityMenu(DownloadManager manager) {
        NestedMenuEntry submenu = new NestedMenuEntry();
        for (DownloadPriorityEnum priority : DownloadPriorityEnum.values()) {
            submenu.put(priority.getDisplayName(),
                new RunnableMenuEntry(() -> {
                    manager.updatePriority(this, priority);
                }, () -> priority.getIconAsset()));
        }

        return submenu;
    }

    public void updateMediaRightClickOptions() {
        if (rightClickMenu.isEmpty()) {
            return;
        }

        Runnable removeAction = () -> Stream.of(
            "gui.delete_files",
            "gui.play_video",
            "gui.play_audio",
            "gui.view_image",
            "gui.open_downloaded_directory",
            "gui.open_as_audio_playlist",
            "gui.open_as_video_playlist"
        ).forEach(action -> removeRightClick(l10n(action)));

        if (!finalMediaFiles.isEmpty()) {
            addRightClick(l10n("gui.delete_files"), () -> {
                deleteMediaFiles();

                removeAction.run();
            });

            int audioMediaCount = 0;
            int videoMediaCount = 0;

            for (File file : finalMediaFiles) {
                if (file.isFile()) {// TODO: CappedActionMenuEntry -> limit these calls to a sane ceiling
                    if (addMediaAction(file, VideoContainerEnum.class, "gui.play_video")) {
                        videoMediaCount++;
                    }

                    if (addMediaAction(file, AudioContainerEnum.class, "gui.play_audio")) {
                        audioMediaCount++;
                    }

                    addMediaAction(file, ImageContainerEnum.class, "gui.view_image");
                } else if (file.isDirectory()) {
                    addRightClick(l10n("gui.open_downloaded_directory"),
                        () -> main.open(file));
                }
            }

            if (audioMediaCount >= 2) {
                removeRightClick(l10n("gui.play_audio"));
                addRightClick(l10n("gui.open_as_audio_playlist"), () -> {
                    List<File> playableFiles = finalMediaFiles.stream()
                        .filter(file -> file.isFile() && isMediaType(file, AudioContainerEnum.class))
                        .collect(Collectors.toList());

                    main.openPlaylist(playableFiles);
                });
            }

            if (videoMediaCount >= 2) {
                removeRightClick(l10n("gui.play_video"));
                addRightClick(l10n("gui.open_as_video_playlist"), () -> {
                    List<File> playableFiles = finalMediaFiles.stream()
                        .filter(file -> file.isFile() && isMediaType(file, VideoContainerEnum.class))
                        .collect(Collectors.toList());

                    main.openPlaylist(playableFiles);
                });
            }
        } else {
            removeAction.run();
        }
    }

    private <T extends Enum<T> & IContainerEnum> boolean addMediaAction(File file, Class<T> enumClass, String actionKey) {
        if (isMediaType(file, enumClass)) {
            addRightClick(l10n(actionKey), () -> {
                if (!play(enumClass, false)) {
                    main.openDownloadsDirectory();
                }
            });

            return true;
        }

        return false;
    }

    private IMenuEntry constructLogMenu(ConcurrentLinkedHashSet<String> logEntries) {
        return new MultiActionMenuEntry<>(() -> logEntries.snapshotAsList(), (entries) -> {
            List<String> finalText = new ArrayList<>();

            for (List<String> entry : entries) {
                StringBuilder builder = new StringBuilder();
                for (String line : entry) {
                    builder.append(line).append(System.lineSeparator());
                }

                if (entries.size() > 1) {
                    builder.append("---");
                }

                finalText.add(builder.toString());
            }

            main.getClipboardManager().copyTextToClipboard(finalText);
        });
    }

    private IMenuEntry constructCommandLineMenu(List<String> commandLineArguments) {
        return new MultiActionMenuEntry<>(() -> commandLineArguments, (entries) -> {
            List<String> finalText = new ArrayList<>();

            for (List<String> entry : entries) {
                if (entry.isEmpty()) {
                    continue;
                }

                finalText.add(StringUtils.escapeAndBuildCommandLine(entry));
            }

            main.getClipboardManager().copyTextToClipboard(finalText);
        });
    }

    @Override
    public Long getCheckpointKey() {
        return downloadId;
    }

    @Override
    public long checkpointFingerprint() {
        return EntityFingerprint.of(toCheckpointEntity());
    }

    public QueueEntryEntity toCheckpointEntity() {
        return buildEntity(false);
    }

    public QueueEntryEntity toEntity() {
        return buildEntity(true);
    }

    private QueueEntryEntity buildEntity(boolean forceLoadLazyFields) {
        QueueEntryEntity entity = new QueueEntryEntity();

        entity.setOriginalUrl(getOriginalUrl());
        entity.setUrl(getUrl());
        entity.setDownloadId(getDownloadId());
        entity.setFilterId(getFilterId());
        entity.setFilter(getOriginalFilter());

        entity.getDownloaderBlacklist().addAll(getDownloaderBlacklist());

        if (forceLoadLazyFields || mediaInfoLoaded.get()) {
            if (getMediaInfo() != null) {
                entity.setMediaInfo(getMediaInfo().toEntity(getDownloadId()));
            }
        }

        entity.setForcedDownloader(getForcedDownloader());
        entity.setForcedFormatId(getForcedFormatId());
        entity.setPendingFormats(new ArrayList<>(snapshotPendingFormats()));

        entity.setCurrentDownloader(getCurrentDownloader());
        entity.setCurrentDownloadType(getCurrentDownloadType());
        entity.setCurrentQueueCategory(getCurrentQueueCategory());
        entity.setCurrentDownloadPriority(getDownloadPriority());
        entity.setCurrentDownloadSequence(getCurrentSequence());
        entity.setDownloadStatus(getDownloadStatus());
        entity.setLastStatusMessage(getLastStatusMessage());

        entity.setDownloadStarted(getDownloadStarted().get());
        entity.setDownloadSkipped(getDownloadSkipped().get());
        entity.setPlaylist(isPlaylist());
        // Runtime properties, do not save.
        //entity.setCancelHook(getCancelHook().get());
        //entity.setRunning(isRunning());

        entity.setRetryCounter(getRetryCounter().get());
        entity.setQueried(getQueried().get());

        if (getTmpDirectory() != null) {
            entity.setTmpDirectoryPath(getTmpDirectory().getAbsolutePath());
        }

        entity.setCustomDownloadDirectory(getCustomDownloadDirectory());

        entity.setMediaFilePaths(getFinalMediaFiles().stream()
            .map(File::getAbsolutePath)
            .sorted()
            .collect(Collectors.toCollection(ArrayList::new)));

        if (forceLoadLazyFields || thumbnailUrlsLoaded.get()) {
            entity.setThumbnailUrls(new ArrayList<>(getThumbnailUrls()));
        }

        if (forceLoadLazyFields || lastCommandLineLoaded.get()) {
            entity.setLastCommandLine(new ArrayList<>(getLastCommandLine()));
        }

        if (forceLoadLazyFields || errorLogLoaded.get()) {
            entity.setErrorLog(getErrorLog().snapshotAsList());
        }

        if (forceLoadLazyFields || downloadLogLoaded.get()) {
            entity.setDownloadLog(getDownloadLog().snapshotAsList());
        }

        if (forceLoadLazyFields || playlistItemUploadTimesLoaded.get()) {
            Map<String, Long> uploadTimesMillis = new TreeMap<>();
            getPlaylistItemUploadTimes().forEach((path, time) -> {
                if (time != null) {
                    uploadTimesMillis.put(path, time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
                }
            });
            entity.setPlaylistItemUploadTimes(uploadTimesMillis);
        }

        return entity;
    }

    @SuppressWarnings("deprecation")
    public static QueueEntry fromEntity(QueueEntryEntity entity, MediaCard mediaCard, List<AbstractDownloader> downloaders) {
        QueueEntry queueEntry = new QueueEntry(
            GDownloader.getInstance(),
            mediaCard,
            entity.getFilterId(),
            entity.getFilter(),
            entity.getOriginalUrl(),
            entity.getUrl(),
            entity.getDownloadId(),
            downloaders
        );

        queueEntry.resetDownloaderBlacklist();
        for (DownloaderIdEnum downloaderId : entity.getDownloaderBlacklist()) {
            queueEntry.blackListDownloader(downloaderId);
        }

//        if (entity.getMediaInfo() != null) {
//            queueEntry.setMediaInfo(MediaInfo.fromEntity(entity.getMediaInfo()));
//        }
        queueEntry.setForcedDownloader(entity.getForcedDownloader());
        queueEntry.setForcedFormatId(entity.getForcedFormatId());
        for (String formatId : entity.getPendingFormats()) {
            queueEntry.queueFormatForDownload(formatId);
        }

        queueEntry.setCurrentDownloader(entity.getCurrentDownloader());
        queueEntry.setCurrentDownloadType(entity.getCurrentDownloadType());
        queueEntry.setCurrentQueueCategory(entity.getCurrentQueueCategory());
        // Null checks are needed here because these fields are new
        queueEntry.setDownloadPriority(entity.getCurrentDownloadPriority() != null
            ? entity.getCurrentDownloadPriority() : DownloadPriorityEnum.NORMAL);
        queueEntry.setCurrentSequence(entity.getCurrentDownloadSequence());

        if (entity.getDownloadStatus() != null && entity.getLastStatusMessage() != null) {
            queueEntry.updateStatusQuiet(entity.getDownloadStatus(), entity.getLastStatusMessage());
        }

        queueEntry.getDownloadStarted().set(entity.isDownloadStarted());
        queueEntry.getDownloadSkipped().set(entity.isDownloadSkipped());
        queueEntry.setPlaylist(entity.isPlaylist());
        //queueEntry.getCancelHook().set(entity.isCancelHook());
        //queueEntry.getRunning().set(entity.isRunning());
        queueEntry.getRetryCounter().set(entity.getRetryCounter());
        queueEntry.getQueried().set(entity.isQueried());

        if (entity.getTmpDirectoryPath() != null && !entity.getTmpDirectoryPath().isEmpty()) {
            queueEntry.setTmpDirectory(new File(entity.getTmpDirectoryPath()));
        }

        queueEntry.setCustomDownloadDirectory(entity.getCustomDownloadDirectory());

        // Deprecated field, extract contents for migration.
        for (String path : entity.getFinalMediaFilePaths()) {
            queueEntry.getFinalMediaFiles().add(new File(path));
        }

        for (String path : entity.getMediaFilePaths()) {
            queueEntry.getFinalMediaFiles().add(new File(path));
        }

//        queueEntry.getThumbnailUrls().clear();
//        queueEntry.getThumbnailUrls().addAll(entity.getThumbnailUrls());
//        queueEntry.setLastCommandLine(entity.getLastCommandLine());
//
//        queueEntry.getErrorLog().clear();
//        queueEntry.getErrorLog().addAll(entity.getErrorLog());
//
//        queueEntry.getDownloadLog().clear();
//        queueEntry.getDownloadLog().addAll(entity.getDownloadLog());
        return queueEntry;
    }
}
