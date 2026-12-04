package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.ArtistService;
import com.ghost.publishing.service.EventService;
import com.ghost.publishing.service.FileStorage;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Optional;

/** Выдача изображений: только тем, кому разрешено ролевой моделью (иначе 404 и запись в аудит). */
@Controller
@RequestMapping("/files")
public class FilesController {
    private final ArtistService artists;
    private final FileStorage files;
    private final EventService events;

    public FilesController(ArtistService artists, FileStorage files, EventService events) {
        this.artists = artists;
        this.files = files;
        this.events = events;
    }

    @GetMapping("/portfolio/{id}")
    public ResponseEntity<byte[]> portfolio(@PathVariable long id, @AuthenticationPrincipal GhostUser me, HttpServletRequest req) {
        return send(artists.portfolioPathFor(id, me.getId(), me.getRole()), me, req);
    }

    @GetMapping("/illustration/{id}")
    public ResponseEntity<byte[]> illustration(@PathVariable long id, @AuthenticationPrincipal GhostUser me, HttpServletRequest req) {
        return send(artists.illustrationPathFor(id, me.getId(), me.getRole()), me, req);
    }

    @GetMapping("/illustration-version/{id}")
    public ResponseEntity<byte[]> version(@PathVariable long id, @AuthenticationPrincipal GhostUser me, HttpServletRequest req) {
        return send(artists.versionPathFor(id, me.getId(), me.getRole()), me, req);
    }

    private ResponseEntity<byte[]> send(Optional<String> path, GhostUser me, HttpServletRequest req) {
        if (path.isEmpty()) {
            events.audit(me.getId(), "ACCESS_DENIED", "files", null, req.getRequestURI(), Web.ip(req), Web.ua(req));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        try {
            return ResponseEntity.ok().contentType(MediaType.parseMediaType(FileStorage.contentType(path.get())))
                    .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff").body(files.read(path.get()));
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
