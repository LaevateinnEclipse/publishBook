package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.report.LayoutPdf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Макет-конструктор: формат, обложка и упорядоченные блоки «какой текст / какая иллюстрация и где». Собирает редактор проекта. */
@Service
public class LayoutService {
    public record Format(long id, String name, int widthMm, int heightMm) {}
    public record Layout(long id, long projectId, long formatId, String format, int pages, String status, Long coverId) {}
    public record Block(long id, int position, Long chapterId, Integer ordinal, String chapterName, int chars,
                        Long illustrationId, String imagePosition, String note) {}

    private static final Set<String> POSITIONS = Set.of("top", "bottom", "full");

    private final JdbcClient db;
    private final CryptoService crypto;
    private final FileStorage files;

    public LayoutService(JdbcClient db, CryptoService crypto, FileStorage files) {
        this.db = db;
        this.crypto = crypto;
        this.files = files;
    }

    public List<Format> formats() {
        return db.sql("select format_id, name, width_mm, height_mm from book_formats order by format_id")
                .query((rs, i) -> new Format(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4))).list();
    }

    private Layout map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        long cover = rs.getLong("cover_illustration_id");
        boolean has = !rs.wasNull();
        return new Layout(rs.getLong("layout_id"), rs.getLong("project_id"), rs.getLong("format_id"), rs.getString("format"),
                rs.getInt("pages"), rs.getString("status"), has ? cover : null);
    }

    private static final String SEL = "select layout_id, project_id, format_id, format, pages, status, cover_illustration_id from layouts";

    public Optional<Layout> byProject(long projectId) {
        return db.sql(SEL + " where project_id = :p").param("p", projectId).query(this::map).optional();
    }

    public Optional<Layout> byId(long layoutId) {
        return db.sql(SEL + " where layout_id = :l").param("l", layoutId).query(this::map).optional();
    }

    public boolean ownedByEditor(long layoutId, long editorId) {
        Long n = db.sql("select count(*) from layouts l join projects p on p.project_id = l.project_id where l.layout_id = :l and p.editor_id = :e")
                .param("l", layoutId).param("e", editorId).query(Long.class).single();
        return n != null && n > 0;
    }

    /** Менеджер производства видит утверждённые макеты проектов, уже переданных в производство. */
    public boolean visibleToProduction(long layoutId) {
        Long n = db.sql("select count(*) from layouts l join projects p on p.project_id = l.project_id where l.layout_id = :l and l.status = 'approved' and p.status <> 'editing'")
                .param("l", layoutId).query(Long.class).single();
        return n != null && n > 0;
    }

    public List<Block> blocks(long layoutId) {
        return db.sql("""
                select b.block_id, b.position, b.chapter_id, c.ordinal, c.name, coalesce(length(c.chapter_text), 0),
                       b.illustration_id, b.image_position, b.note
                  from layout_blocks b left join chapters c on c.chapter_id = b.chapter_id
                 where b.layout_id = :l order by b.position
                """).param("l", layoutId).query((rs, i) -> {
            long ch = rs.getLong(3);
            boolean hasCh = !rs.wasNull();
            int ord = rs.getInt(4);
            boolean hasOrd = !rs.wasNull();
            long il = rs.getLong(7);
            boolean hasIl = !rs.wasNull();
            return new Block(rs.getLong(1), rs.getInt(2), hasCh ? ch : null, hasOrd ? ord : null, rs.getString(5), rs.getInt(6),
                    hasIl ? il : null, rs.getString(8), rs.getString(9));
        }).list();
    }

    /** Грубая оценка объёма: ~1800 знаков на страницу + по странице на иллюстрацию + служебные листы. Точное число пишет БД при утверждении. */
    public static int estimatePages(List<Block> blocks) {
        Set<Long> seen = new HashSet<>();
        long chars = 0;
        int imgs = 0;
        for (Block b : blocks) {
            if (b.chapterId() != null && seen.add(b.chapterId())) chars += b.chars();
            if (b.illustrationId() != null) imgs++;
        }
        return (int) Math.max(8, chars / 1800 + imgs + 4);
    }

    // ---------- изменения (только редактор своего проекта, пока макет — черновик) ----------
    @Transactional
    public void create(long projectId, long editorId, long formatId) {
        int n = db.sql("""
                insert into layouts(project_id, format_id, format, pages)
                select p.project_id, f.format_id, f.name, 8 from projects p, book_formats f
                 where p.project_id = :p and p.editor_id = :e and f.format_id = :f
                """).param("p", projectId).param("e", editorId).param("f", formatId).update();
        if (n == 0) throw new IllegalArgumentException("Проект не найден, не ваш или выбран неизвестный формат");
    }

    @Transactional
    public void setFormat(long layoutId, long editorId, long formatId) {
        int n = db.sql("""
                update layouts l set format_id = f.format_id, format = f.name
                  from book_formats f, projects p
                 where l.layout_id = :l and f.format_id = :f and p.project_id = l.project_id and p.editor_id = :e and l.status = 'draft'
                """).param("l", layoutId).param("f", formatId).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Формат изменить нельзя: макет утверждён, не ваш или формат неизвестен");
    }

    @Transactional
    public void setCover(long layoutId, long editorId, long illustrationId) {
        int n = db.sql("""
                update layouts l set cover_illustration_id = :i from projects p
                 where l.layout_id = :l and p.project_id = l.project_id and p.editor_id = :e and l.status = 'draft'
                """).param("l", layoutId).param("i", illustrationId).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Обложку выбрать нельзя: макет утверждён или не ваш");
    }

    @Transactional
    public void addBlock(long layoutId, long editorId, Long chapterId, Long illustrationId, String imagePosition, String note) {
        if (chapterId == null && illustrationId == null) throw new IllegalArgumentException("Выберите текст (главу) или иллюстрацию для блока");
        String pos = imagePosition == null || imagePosition.isBlank() ? "top" : imagePosition;
        if (!POSITIONS.contains(pos)) throw new IllegalArgumentException("Положение изображения: сверху, снизу или на всю страницу");
        if (note != null && note.length() > 200) throw new IllegalArgumentException("Заметка — не длиннее 200 символов");
        int n = db.sql("""
                insert into layout_blocks(layout_id, position, chapter_id, illustration_id, image_position, note)
                select l.layout_id, coalesce((select max(b.position) from layout_blocks b where b.layout_id = l.layout_id), 0) + 1,
                       cast(:c as bigint), cast(:i as bigint), :pos, cast(:note as varchar)
                  from layouts l join projects p on p.project_id = l.project_id
                 where l.layout_id = :l and p.editor_id = :e and l.status = 'draft'
                """).param("l", layoutId).param("e", editorId).param("c", chapterId).param("i", illustrationId)
                .param("pos", pos).param("note", note == null || note.isBlank() ? null : note.trim()).update();
        if (n == 0) throw new IllegalArgumentException("Блок добавить нельзя: макет утверждён или не ваш");
    }

    @Transactional
    public void removeBlock(long blockId, long editorId) {
        int n = db.sql("""
                delete from layout_blocks b using layouts l, projects p
                 where b.block_id = :b and l.layout_id = b.layout_id and p.project_id = l.project_id and p.editor_id = :e and l.status = 'draft'
                """).param("b", blockId).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Блок удалить нельзя: макет утверждён или не ваш");
    }

    /** Сдвиг блока вверх (dir < 0) или вниз (dir > 0): меняется местами с соседним. */
    @Transactional
    public void moveBlock(long blockId, long editorId, int dir) {
        var cur = db.sql("""
                select b.layout_id, b.position from layout_blocks b join layouts l on l.layout_id = b.layout_id
                  join projects p on p.project_id = l.project_id
                 where b.block_id = :b and p.editor_id = :e and l.status = 'draft'
                """).param("b", blockId).param("e", editorId)
                .query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).optional()
                .orElseThrow(() -> new IllegalArgumentException("Блок нельзя переместить: макет утверждён или не ваш"));
        String q = dir < 0
                ? "select block_id, position from layout_blocks where layout_id = :l and position < :pos order by position desc limit 1"
                : "select block_id, position from layout_blocks where layout_id = :l and position > :pos order by position asc limit 1";
        var nb = db.sql(q).param("l", cur[0]).param("pos", cur[1]).query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).optional();
        if (nb.isEmpty()) return;
        db.sql("update layout_blocks set position = :p where block_id = :b").param("p", nb.get()[1]).param("b", blockId).update();
        db.sql("update layout_blocks set position = :p where block_id = :b").param("p", cur[1]).param("b", nb.get()[0]).update();
    }

    /** Утверждение: все проверки («весь текст размещён», обложка, блоки) и подсчёт страниц делает функция БД. */
    @Transactional
    public void approve(long layoutId, long editorId) {
        db.sql("select fn_approve_layout(cast(:l as bigint), cast(:e as bigint))").param("l", layoutId).param("e", editorId)
                .query().listOfRows();
    }

    // ---------- PDF-макет для скачивания ----------
    private byte[] readOrNull(String path) {
        if (path == null) return null;
        try {
            return files.read(path);
        } catch (IOException e) {
            return null;
        }
    }

    public String pdfFileName(Layout l) {
        return "maket_" + l.projectId() + ".pdf";
    }

    public byte[] pdf(long layoutId) {
        record Head(String title, String author, int w, int h, String format, String coverPath) {}
        Head head = db.sql("""
                select m.name, a.surname, a.name, f.width_mm, f.height_mm, f.name, ci.image_path
                  from layouts l join projects p on p.project_id = l.project_id join manuscripts m on m.manuscript_id = p.manuscript_id
                  join users a on a.user_id = m.author_id join book_formats f on f.format_id = l.format_id
                  left join illustrations ci on ci.illustration_id = l.cover_illustration_id
                 where l.layout_id = :l
                """).param("l", layoutId).query((rs, i) -> new Head(rs.getString(1),
                (crypto.decrypt(rs.getString(2)) + " " + crypto.decrypt(rs.getString(3))).trim(), rs.getInt(4), rs.getInt(5),
                rs.getString(6), rs.getString(7))).optional().orElseThrow(() -> new IllegalArgumentException("Макет не найден"));
        List<LayoutPdf.Block> blocks = new ArrayList<>();
        db.sql("""
                select c.name, c.chapter_text, i.image_path, b.image_position
                  from layout_blocks b left join chapters c on c.chapter_id = b.chapter_id
                  left join illustrations i on i.illustration_id = b.illustration_id
                 where b.layout_id = :l order by b.position
                """).param("l", layoutId).query((rs, i) -> {
            blocks.add(new LayoutPdf.Block(rs.getString(1), rs.getString(2), readOrNull(rs.getString(3)), rs.getString(4)));
            return null;
        }).list();
        return LayoutPdf.render(new LayoutPdf.Data(head.title(), head.author(), head.format(), head.w(), head.h(),
                readOrNull(head.coverPath()), LocalDate.now().getYear(), blocks));
    }
}
