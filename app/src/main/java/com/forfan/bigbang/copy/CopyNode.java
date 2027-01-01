package com.forfan.bigbang.copy;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Parcel;
import android.os.Parcelable;

import java.util.HashMap;
import java.util.Map;

public class CopyNode implements Parcelable {

    public static final char SPRITE_MARKER_START = '\uE001';
    public static final char SPRITE_MARKER_END = '\uE01F';

    public static final int FLAG_FROM_TEXT = 1;
    public static final int FLAG_IS_LEAF = 1 << 1;
    public static final int FLAG_IS_IMAGE = 1 << 2;
    public static final int FLAG_IS_TEXT_WIDGET = 1 << 3;
    public static final int FLAG_HAS_METADATA = 1 << 4;
    public static final int FLAG_PIXEL_VERIFIED = 1 << 5;
    public static final int FLAG_BLANK_GHOST = 1 << 6;
    public static final int FLAG_DIMMED_BG = 1 << 7;
    public static final int FLAG_BRIGHT_FG = 1 << 8;
    public static final int FLAG_IS_EDIT_TEXT = 1 << 9;
    public static final int FLAG_BRIGHT_CARD = 1 << 10;
    public static final int FLAG_MODAL_SCRIM_CANDIDATE = 1 << 11;
    public static final int FLAG_REPORTED_INVISIBLE = 1 << 12;

    public static final Creator<CopyNode> CREATOR = new Creator<CopyNode>() {
        @Override
        public CopyNode createFromParcel(Parcel source) {
            return new CopyNode(source);
        }

        @Override
        public CopyNode[] newArray(int size) {
            return new CopyNode[size];
        }
    };

    private final Rect bound;
    private final String content;
    private final int flags;
    private final int treeOrder;
    private final int inkFillPermille;
    // In-process rich text with private-use placeholders (\uE001..\uE01F) for proprietary app stickers/icons
    // (e.g. WeChat [庆祝]/[烟花]/2️⃣) so Visual Text Edit preserves 100% pixel-identical inline icons while
    // plain-text Copy / Word Segmentation / Vault stay clean!
    private transient String richContent;
    private transient Map<Character, Bitmap> inlineSprites;

    public CopyNode(Rect bound, String content) {
        this(bound, content, 0, 0, 0);
    }

    public CopyNode(Rect bound, String content, int flags, int treeOrder) {
        this(bound, content, flags, treeOrder, 0);
    }

    public CopyNode(Rect bound, String content, int flags, int treeOrder, int inkFillPermille) {
        this.bound = bound;
        this.content = content;
        this.flags = flags;
        this.treeOrder = treeOrder;
        this.inkFillPermille = inkFillPermille;
    }

    public CopyNode(Parcel in) {
        this.bound = new Rect(in.readInt(), in.readInt(), in.readInt(), in.readInt());
        this.content = in.readString();
        this.flags = in.dataAvail() >= 4 ? in.readInt() : 0;
        this.treeOrder = in.dataAvail() >= 4 ? in.readInt() : 0;
        this.inkFillPermille = in.dataAvail() >= 4 ? in.readInt() : 0;
    }

    public long caculateSize() {
        return (long) this.bound.width() * (long) this.bound.height();
    }

    public Rect getBound() {
        return this.bound;
    }

    public String getContent() {
        return this.content;
    }

    public String getRichContent() {
        return this.richContent != null ? this.richContent : this.content;
    }

    public Map<Character, Bitmap> getInlineSprites() {
        return this.inlineSprites;
    }

    public boolean hasInlineSprites() {
        return this.inlineSprites != null && !this.inlineSprites.isEmpty();
    }

    public void setInlineSprites(String richContent, Map<Character, Bitmap> sprites) {
        if (sprites != null && !sprites.isEmpty()) {
            this.richContent = richContent != null ? richContent : this.content;
            this.inlineSprites = new HashMap<>(sprites);
        } else {
            this.richContent = null;
            this.inlineSprites = null;
        }
    }

    public void copyInlineSpritesFrom(CopyNode other) {
        if (other != null && other.hasInlineSprites()) {
            setInlineSprites(other.richContent, other.inlineSprites);
        }
    }

    public static boolean isSpriteMarker(char c) {
        return c >= SPRITE_MARKER_START && c <= SPRITE_MARKER_END;
    }

    public static String stripSpriteMarkers(String s) {
        if (s == null || s.isEmpty()) return s == null ? "" : s;
        boolean found = false;
        for (int i = 0; i < s.length(); i++) {
            if (isSpriteMarker(s.charAt(i))) {
                found = true;
                break;
            }
        }
        if (!found) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!isSpriteMarker(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public int getFlags() {
        return this.flags;
    }

    public int getTreeOrder() {
        return this.treeOrder;
    }

    public int getInkFillPermille() {
        return this.inkFillPermille;
    }

    public boolean hasMetadata() {
        return (this.flags & FLAG_HAS_METADATA) != 0;
    }

    public boolean isFromText() {
        return (this.flags & FLAG_FROM_TEXT) != 0;
    }

    public boolean isLeaf() {
        return (this.flags & FLAG_IS_LEAF) != 0;
    }

    public boolean isImageNode() {
        return (this.flags & FLAG_IS_IMAGE) != 0;
    }

    public boolean isTextWidget() {
        return (this.flags & FLAG_IS_TEXT_WIDGET) != 0;
    }

    public boolean isPixelVerified() {
        return (this.flags & FLAG_PIXEL_VERIFIED) != 0;
    }

    public boolean isBlankGhost() {
        return (this.flags & FLAG_BLANK_GHOST) != 0;
    }

    public boolean isDimmedBackground() {
        return (this.flags & FLAG_DIMMED_BG) != 0;
    }

    public boolean isBrightForeground() {
        return (this.flags & FLAG_BRIGHT_FG) != 0;
    }

    public boolean isEditTextNode() {
        return (this.flags & FLAG_IS_EDIT_TEXT) != 0;
    }

    public boolean isBrightCard() {
        return (this.flags & FLAG_BRIGHT_CARD) != 0;
    }

    public boolean isModalScrimCandidate() {
        return (this.flags & FLAG_MODAL_SCRIM_CANDIDATE) != 0;
    }

    public boolean isReportedInvisible() {
        return (this.flags & FLAG_REPORTED_INVISIBLE) != 0;
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel out, int parcelFlags) {
        out.writeInt(this.bound.left);
        out.writeInt(this.bound.top);
        out.writeInt(this.bound.right);
        out.writeInt(this.bound.bottom);
        out.writeString(this.content);
        out.writeInt(this.flags);
        out.writeInt(this.treeOrder);
        out.writeInt(this.inkFillPermille);
    }

    @Override
    public String toString() {
        return "CopyNode{" +
                "bound=" + bound +
                ", content='" + content + '\'' +
                ", flags=" + flags +
                ", order=" + treeOrder +
                '}';
    }
}
