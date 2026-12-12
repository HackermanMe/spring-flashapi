package io.github.hackermanme.flashapi.export;

import java.util.List;

/**
 * Identity printed on PDF documents. Anything may be null or empty.
 *
 * @param logo        PNG, JPEG or GIF content
 * @param legalName   printed in bold next to the logo
 * @param details     address, registration numbers... one line each
 * @param signatories one signature block each, at the end of the document
 * @param footerNote  printed at the bottom of every page
 */
public record Branding(byte[] logo, String legalName, List<String> details,
                       List<String> signatories, String footerNote) {

    public static final Branding NONE = new Branding(null, null, null, null, null);

    public Branding {
        details = details == null ? List.of() : List.copyOf(details);
        signatories = signatories == null ? List.of() : List.copyOf(signatories);
    }
}
