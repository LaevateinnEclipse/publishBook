package com.ghost.publishing.web;

import com.ghost.publishing.report.ContractPdf;
import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.ContractService;
import com.ghost.publishing.service.EventService;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

/** Выгрузка договора в PDF: только стороне договора, редактору, оформившему его, и бухгалтеру; чужой договор → 404 и запись в аудит. */
@Controller
@RequestMapping("/contracts")
@PreAuthorize("hasAnyRole('AUTHOR','ARTIST','EDITOR','ACCOUNTANT')")
public class ContractPdfController {
    private final ContractService contracts;
    private final EventService events;

    public ContractPdfController(ContractService contracts, EventService events) {
        this.contracts = contracts;
        this.events = events;
    }

    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable long id, @AuthenticationPrincipal GhostUser me, HttpServletRequest req) {
        var data = contracts.pdfData(id, me.getId(), me.getRole()).orElse(null);
        if (data == null) {
            events.audit(me.getId(), "ACCESS_DENIED", "contracts", id, req.getRequestURI(), Web.ip(req), Web.ua(req));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        byte[] bytes = ContractPdf.render(data);
        events.audit(me.getId(), "EXPORT", "contracts", id, "pdf", Web.ip(req), Web.ua(req));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + data.number() + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF).body(bytes);
    }
}
