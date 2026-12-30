package io.github.baba983.nativedo.topic;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.RectF;
import android.net.Uri;
import android.view.View;

import io.github.baba983.nativedo.hooks.NativeDoHooks;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.RichMessageLayout;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ArticleViewer;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.PhotoViewer;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/**
 * Opens a post's image full screen in upstream's {@link PhotoViewer}.
 *
 * <p>A tap on a rich media block goes to the cell's delegate as {@code openArticlePhoto}, not as
 * {@code didPressImage}: upstream's own implementation of it lives in its chat screen and is
 * private, because it wraps the page's media blocks in an adapter. This is that adapter over our
 * rich message, so the viewer is handed the photo the bridge cached rather than Telegram's chat
 * media list, which our messages do not have.</p>
 */
public final class ArticlePhotoViewer {

    public interface Host {
        /** Loaded, readable rows in reading order. Never include a deleted or restricted row. */
        List<MessageObject> galleryMessages();
        void galleryLocate(MessageObject message);
        default PreparedPostBody galleryBody(MessageObject message) { return null; }
    }

    /**
     * The clip a block names, or null when it is not a clip this client carries. The caller that
     * has to fetch it (a tap on it) is the one that needs this.
     */
    public static PostVideo videoOf(TL_iv.PageBlock block) {
        if (!(block instanceof TL_iv.pageBlockVideo)) {
            return null;
        }
        return DiscourseImageBridge.INSTANCE.videoOf(((TL_iv.pageBlockVideo) block).video_id);
    }

    static void openTablePhoto(BaseFragment fragment, MessageObject message, TLRPC.Photo photo) {
        show(fragment, message, null, photo, null, null, true);
    }

    // Reader links have no ChatMessageCell or media layout to enumerate or scroll on close.
    static void openReader(ArticleReader reader, MessageObject source, List<PostImage> images, int index) {
        if (index < 0 || index >= images.size() || source.messageOwner.rich_message == null) return;
        BlocksAdapter adapter = new BlocksAdapter(reader, null, null);
        for (PostImage image : images) {
            if (image.getConcealed()) return;
            adapter.blocks.add(tablePhoto(source, DiscourseImageBridge.INSTANCE.photoOf(image)));
            adapter.messages.add(source);
        }
        groupMedia(source, adapter.blocks);
        adapter.current = adapter.initial = index;
        PhotoViewer viewer = PhotoViewer.getInstance();
        viewer.setParentActivity(reader.getParentActivity(), reader.getResourceProvider());
        viewer.openPhoto(index, adapter, new SourceProvider(adapter, null));
    }

    public static void openPhoto(BaseFragment owner, MessageObject source, PostImage image, RecyclerListView list) {
        if (image == null || image.getConcealed()) return;
        show(owner, source, null, DiscourseImageBridge.INSTANCE.photoOf(image), list, null, false);
    }

    /** A table cell's clip, which upstream lays out as a link and not as a block of its own. */
    static boolean openTableVideo(BaseFragment fragment, MessageObject message, PostVideo video, Runnable streamFailed) {
        if (video.getConcealed()) return false;
        TL_iv.pageBlockVideo block = new TL_iv.pageBlockVideo();
        block.video_id = video.getId();
        if (ArticleViewer.WebPageUtils.getDocumentWithId(message.messageOwner.rich_message, video.getId()) == null) {
            message.messageOwner.rich_message.documents.add(DiscourseImageBridge.INSTANCE.videoDocument(video));
        }
        return show(fragment, message, block, null, null, streamFailed, true);
    }

    public static boolean open(BaseFragment fragment, MessageObject message, TL_iv.PageBlock block) {
        return open(fragment, message, block, null);
    }

    public static boolean open(BaseFragment fragment, MessageObject message, TL_iv.PageBlock block,
                               RecyclerListView list) {
        return open(fragment, message, block, list, null);
    }

    /** [streamFailed] runs, with the viewer closed, when a clip cannot be played from the site. */
    public static boolean open(BaseFragment fragment, MessageObject message, TL_iv.PageBlock block,
                               RecyclerListView list, Runnable streamFailed) {
        return block != null && show(fragment, message, block, null, list, streamFailed, false);
    }

    private static boolean show(BaseFragment fragment, MessageObject source, TL_iv.PageBlock target,
                                TLRPC.Photo photo, RecyclerListView list, Runnable streamFailed, boolean table) {
        if (fragment == null || fragment.getParentActivity() == null || source == null) return false;
        Host host = fragment instanceof Host ? (Host) fragment : null;
        BlocksAdapter adapter = new BlocksAdapter(fragment, host, streamFailed);
        List<MessageObject> rows = host == null ? Collections.singletonList(source) : host.galleryMessages();
        if (!rows.contains(source)) return false;
        for (MessageObject row : rows) {
            if (row == null || row.messageOwner == null || row.messageOwner.rich_message == null
                    || row.richLayout == null || row.deleted) continue;
            PreparedPostBody body = host == null ? null : host.galleryBody(row);
            ArrayList<TL_iv.PageBlock> media = visibleMedia(row, body, row == source ? target : null);
            if (row == source) {
                int selected = media.indexOf(target);
                if (photo != null) {
                    for (int i = 0; i < media.size(); i++) {
                        if (media.get(i) instanceof TL_iv.pageBlockPhoto p && p.photo_id == photo.id) {
                            selected = i;
                            break;
                        }
                    }
                    if (selected < 0 && table) {
                        selected = media.size();
                        media.add(tablePhoto(row, photo));
                    }
                } else if (table) {
                    selected = media.size();
                    media.add(target);
                }
                if (selected < 0) return false;
                adapter.current = adapter.initial = adapter.blocks.size() + selected;
            }
            groupMedia(row, media);
            adapter.blocks.addAll(media);
            adapter.messages.addAll(Collections.nCopies(media.size(), row));
        }
        if (adapter.initial < 0) return false;
        PhotoViewer viewer = PhotoViewer.getInstance();
        viewer.setParentActivity(fragment.getParentActivity(), fragment.getResourceProvider());
        return viewer.openPhoto(adapter.initial, adapter, new SourceProvider(adapter, list));
    }

    // collectMediaBlocks includes children of closed details. Walk the same layout in order,
    // including the links that stand in for photos inside visible table cells.
    private static ArrayList<TL_iv.PageBlock> visibleMedia(MessageObject row, PreparedPostBody body,
                                                          TL_iv.PageBlock tapped) {
        ArrayList<TL_iv.PageBlock> media = new ArrayList<>();
        HashSet<Long> concealed = new HashSet<>();
        if (body != null) {
            for (PostImage image : body.getImages()) if (image.getConcealed()) concealed.add(image.getId());
            for (PostVideo video : body.getVideos()) if (video.getConcealed()) concealed.add(video.getId());
        }
        for (RichMessageLayout.RichBlock block : row.richLayout.blocks) {
            if (!block.isVisible()) continue;
            if (block instanceof RichMessageLayout.RichPhotoBlock photo) media.add(photo.block);
            else if (block instanceof RichMessageLayout.RichVideoBlock video) media.add(video.block);
            else if (block instanceof RichMessageLayout.RichCollageBlock collage) {
                for (RichMessageLayout.MediaCell cell : collage.cells) media.add(cell.pageBlock);
            } else if (block instanceof RichMessageLayout.RichSlideshowBlock slideshow) {
                for (RichMessageLayout.MediaCell cell : slideshow.cells) media.add(cell.pageBlock);
            } else if (block instanceof RichMessageLayout.RichTableBlock table && body != null) {
                for (TL_iv.pageTableRow tr : table.pageBlock.rows) {
                    for (TL_iv.pageTableCell cell : tr.cells) addTablePhotos(row, body, cell.text, media);
                }
            }
        }
        // The original HTML still says concealed after the reader expands a block and taps it.
        // Only the exact visible block delivered by the cell can override that initial state.
        media.removeIf(block -> block != tapped && (block instanceof TL_iv.pageBlockPhoto p && (p.spoiler || concealed.contains(p.photo_id))
                || block instanceof TL_iv.pageBlockVideo v && (v.spoiler || concealed.contains(v.video_id)))
                || ArticleViewer.WebPageUtils.getMedia(row.messageOwner.rich_message, block) == null);
        return media;
    }

    private static void addTablePhotos(MessageObject row, PreparedPostBody body, TL_iv.RichText text,
                                       List<TL_iv.PageBlock> media) {
        if (text == null || text instanceof TL_iv.textSpoiler) return;
        if (text instanceof TL_iv.textUrl) {
            PostImage image = body.getTablePhotos().get(text.url);
            if (image != null && !image.getConcealed()) {
                media.add(tablePhoto(row, DiscourseImageBridge.INSTANCE.photoOf(image)));
            }
        }
        addTablePhotos(row, body, text.text, media);
        for (TL_iv.RichText child : text.texts) addTablePhotos(row, body, child, media);
    }

    private static TL_iv.pageBlockPhoto tablePhoto(MessageObject row, TLRPC.Photo photo) {
        TL_iv.RichMessage page = row.messageOwner.rich_message;
        if (ArticleViewer.WebPageUtils.getPhotoWithId(page, photo.id) == null) page.photos.add(photo);
        TL_iv.pageBlockPhoto block = new TL_iv.pageBlockPhoto();
        block.photo_id = photo.id;
        return block;
    }

    /**
     * Gives the viewer's strip what upstream's own chat media has and this client's page blocks do
     * not: a group id per cell and the cell's own thumb.
     *
     * <p>Upstream groups the strip by {@code PageBlock.groupId} and draws each cell from
     * {@code PageBlock.thumb}/{@code thumbObject} - the same fields its article viewer fills in
     * {@code ArticleViewer.addAllMediaFromBlock}. Our blocks are built by the bridge and carry
     * neither, so the strip never appeared. Every picture this message holds goes into one group,
     * named by the message, so the strip offers exactly this message's media and never stitches a
     * neighbouring post's pictures onto it. A message with one picture is left ungrouped - upstream
     * groups only galleries, and an id of its own would make it draw an empty strip. The thumb
     * prefers the site's own smaller preview (the same one the block draws), falling back to the
     * closest regular size - the original - when there is none.</p>
     */
    private static void groupMedia(MessageObject message, List<TL_iv.PageBlock> media) {
        if (media.size() < 2) {
            if (!media.isEmpty()) media.get(0).groupId = 0;
            return;
        }
        TL_iv.RichMessage page = message.messageOwner.rich_message;
        int groupId = message.getId();
        if (groupId == 0) {
            groupId = 1;
        }
        for (TL_iv.PageBlock block : media) {
            block.groupId = groupId;
            TLObject item = ArticleViewer.WebPageUtils.getMedia(page, block);
            if (item instanceof TLRPC.Photo) {
                TLRPC.Photo photo = (TLRPC.Photo) item;
                TLRPC.PhotoSize thumb = NativeDoHooks.photoThumbSize(photo.sizes);
                if (thumb == null) {
                    thumb = FileLoader.getClosestPhotoSizeWithSize(photo.sizes, 56, true);
                }
                block.thumb = thumb;
                block.thumbObject = photo;
            } else if (item instanceof TLRPC.Document) {
                TLRPC.Document document = (TLRPC.Document) item;
                block.thumb = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, 56, true);
                block.thumbObject = document;
            }
        }
    }

    /** ChatActivity's rich-media source lookup, using this topic's list and actual content insets. */
    private static class SourceProvider extends NativeDoHooks.GalleryProvider {
        private final BlocksAdapter adapter;
        private final RecyclerListView list;

        SourceProvider(BlocksAdapter adapter, RecyclerListView list) {
            this.adapter = adapter;
            this.list = list;
        }

        @Override
        public void onClose() {
            adapter.galleryClosed();
        }

        @Override
        public PhotoViewer.PlaceProviderObject getPlaceForPhoto(MessageObject messageObject,
                TLRPC.FileLocation fileLocation, int index, boolean needPreview, boolean closing) {
            MessageObject message = adapter.message(index);
            if (message == null) return null;
            // Unlike updateSlideshowCell, this runs after the swipe commits, even offscreen.
            if (!needPreview && !closing) {
                boolean changed = message != adapter.message(adapter.current);
                adapter.current = index;
                if (changed && adapter.host != null) adapter.host.galleryLocate(message);
            }
            if (needPreview && !closing && adapter.host instanceof ArticleReader reader
                    && adapter.get(index) instanceof TL_iv.pageBlockVideo video) {
                return reader.videoPlace(video.video_id);
            }
            if (list == null || !list.isAttachedToWindow() || !list.isShown()) return null;
            int[] listCoords = new int[2];
            list.getLocationInWindow(listCoords);
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                if (!(child instanceof ChatMessageCell) || !child.isShown()) continue;
                ChatMessageCell cell = (ChatMessageCell) child;
                MessageObject current = cell.getMessageObject();
                if (current != message || current.richLayout == null) continue;
                int[] offset = new int[2];
                ImageReceiver receiver = current.richLayout.findMediaImageReceiver(adapter.get(index), offset);
                if (receiver == null) continue;
                int[] coords = new int[2];
                cell.getLocationInWindow(coords);
                coords[0] += cell.getTextX() + offset[0];
                coords[1] += cell.getTextY() + offset[1];
                // A long text cell can stay attached while its photo is outside the viewport.
                RectF bounds = new RectF(receiver.getDrawRegion());
                bounds.offset(coords[0], coords[1]);
                if (!bounds.intersect(listCoords[0] + list.getPaddingLeft(),
                        listCoords[1] + list.getPaddingTop(),
                        listCoords[0] + list.getWidth() - list.getPaddingRight(),
                        listCoords[1] + list.getHeight() - list.getPaddingBottom())) continue;
                PhotoViewer.PlaceProviderObject source = new PhotoViewer.PlaceProviderObject();
                source.viewX = coords[0];
                source.viewY = coords[1];
                source.parentView = list;
                source.imageReceiver = receiver;
                source.thumb = receiver.getBitmapSafe();
                source.radius = receiver.getRoundRadius(true);
                source.clipTopAddition = list.getPaddingTop();
                source.clipBottomAddition = list.getPaddingBottom();
                if (!closing) currentSource = receiver;
                return source;
            }
            return null;
        }
    }

    /**
     * Hands a clip to the player the device has, with the site's own address for it: the file
     * streams instead of waiting for a download, and nothing is copied into an app cache that a
     * long video would fill.
     */
    public static boolean stream(BaseFragment fragment, TL_iv.PageBlock block) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return false;
        }
        PostVideo video = videoOf(block);
        if (video == null) {
            return false;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(video.getUrl()), "video/*");
            fragment.getParentActivity().startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            // A device with no player for it is not a crash; the block stays as it was drawn.
            FileLog.e(e);
            return false;
        }
    }

    private static class BlocksAdapter extends ForumGallery implements PhotoViewer.PageBlocksAdapter, NativeDoHooks.PageVideoHost {
        final ArticlePhotoViewer.Host host;
        private final List<MessageObject> messages = new ArrayList<>();
        private final List<TL_iv.PageBlock> blocks = new ArrayList<>();
        private final Runnable streamFailed;
        private int initial = -1;
        private int current;

        BlocksAdapter(BaseFragment owner, ArticlePhotoViewer.Host host, Runnable streamFailed) {
            super(owner);
            this.host = host;
            this.streamFailed = streamFailed;
        }

        @Override
        public boolean onPageVideoError(int index) {
            if (streamFailed == null || index != initial || index != current || !isVideo(index)) return false;
            File file = getFile(index);
            if (file != null && file.exists()) return false;
            PhotoViewer.getInstance().closePhoto(false, false);
            streamFailed.run();
            return true;
        }

        @Override
        protected MessageObject message(int index) {
            return index >= 0 && index < messages.size() ? messages.get(index) : null;
        }

        @Override
        protected TLRPC.Photo photo(int index) {
            return getMedia(index) instanceof TLRPC.Photo photo ? photo : null;
        }

        private TL_iv.RichMessage page(int index) {
            MessageObject row = message(index);
            return row == null ? null : row.messageOwner.rich_message;
        }

        private TL_iv.PageBlock block(int index) {
            return index >= 0 && index < blocks.size() ? blocks.get(index) : null;
        }

        @Override
        public int getItemsCount() {
            return blocks.size();
        }

        @Override
        public TL_iv.PageBlock get(int index) {
            return block(index);
        }

        @Override
        public List<TL_iv.PageBlock> getAll() {
            return blocks;
        }

        @Override
        public boolean isVideo(int index) {
            return ArticleViewer.WebPageUtils.isVideo(page(index), block(index));
        }

        @Override
        public TLObject getMedia(int index) {
            return ArticleViewer.WebPageUtils.getMedia(page(index), block(index));
        }

        @Override
        public File getFile(int index) {
            return ArticleViewer.WebPageUtils.getMediaFile(page(index), block(index));
        }

        @Override
        public String getFileName(int index) {
            TLObject media = getMedia(index);
            if (media instanceof TLRPC.Photo) {
                media = FileLoader.getClosestPhotoSizeWithSize(
                        ((TLRPC.Photo) media).sizes, AndroidUtilities.getPhotoSize());
            }
            return FileLoader.getAttachFileName(media);
        }

        @Override
        public CharSequence getCaption(int index) {
            TL_iv.PageBlock item = block(index);
            if (item == null || item.caption == null || item.caption.text == null) return null;
            CharSequence text = org.telegram.ui.iv.RichTextStyle.toSpannable(item.caption.text);
            return android.text.TextUtils.isEmpty(text) ? null : text;
        }

        @Override
        public TLRPC.PhotoSize getFileLocation(TLObject media, int[] size) {
            TLRPC.PhotoSize full;
            if (media instanceof TLRPC.Photo) {
                full = FileLoader.getClosestPhotoSizeWithSize(
                        ((TLRPC.Photo) media).sizes, AndroidUtilities.getPhotoSize());
            } else if (media instanceof TLRPC.Document) {
                TLRPC.Document document = (TLRPC.Document) media;
                full = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, 320, false, null, true);
                if (full == null) full = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, 90);
                // Never ask Telegram for a poster still in flight from the site.
                if (full != null && FileLoader.getInstance(0).getPathToAttach(full, true).length() == 0) full = null;
            } else {
                return null;
            }
            // ChatActivity uses -1 for missing posters so the adjacent page still has a drawable.
            size[0] = full == null || full.size == 0 ? -1 : full.size;
            return full;
        }

        @Override
        public void updateSlideshowCell(TL_iv.PageBlock currentPageBlock) {
            int index = blocks.indexOf(currentPageBlock);
            MessageObject messageObject = message(index);
            if (messageObject == null) return;
            if (messageObject.richLayout != null) {
                messageObject.richLayout.setSlideshowPage(currentPageBlock);
            }
            // Offscreen rows and table links may have no cached original even on unrestricted data.
            if (currentPageBlock instanceof TL_iv.pageBlockPhoto) {
                File file = getFile(index);
                if (file == null || file.length() == 0) {
                    DiscourseImageBridge.INSTANCE.startPhoto(getFileName(index));
                }
            }
        }

        @Override
        public Object getParentObject() {
            return message(current);
        }

        @Override
        public boolean isHardwarePlayer(int index) {
            return false;
        }
    }

    private ArticlePhotoViewer() {
    }
}
