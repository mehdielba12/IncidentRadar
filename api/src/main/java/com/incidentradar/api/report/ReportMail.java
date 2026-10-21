package com.incidentradar.api.report;

import java.util.Locale;
import org.springframework.web.util.HtmlUtils;

/** The weekly report as an email: a plain text part and an HTML part with inline styles (mail clients ignore CSS). */
final class ReportMail {

    private ReportMail() {}

    static String subject(WeeklyReport r) {
        long n = r.incidents().opened();
        return "IncidentRadar — " + r.organizationName() + " — semaine du " + day(r.weekStart()) + " : "
                + (n == 0 ? "aucun incident" : n + (n > 1 ? " incidents" : " incident"));
    }

    /** "1 h 05", "12 min", "45 s", "—". */
    static String duration(Double seconds) {
        if (seconds == null) {
            return "—";
        }
        long s = Math.round(seconds);
        if (s < 60) {
            return s + " s";
        }
        long minutes = Math.round(s / 60.0);
        if (minutes < 60) {
            return minutes + " min";
        }
        if (minutes >= 48 * 60) {
            return (minutes / 1440) + " j " + ((minutes % 1440) / 60) + " h";
        }
        return (minutes / 60) + " h " + String.format(Locale.ROOT, "%02d", minutes % 60);
    }

    /** "12/10" */
    static String day(java.time.LocalDate date) {
        return String.format(Locale.ROOT, "%02d/%02d", date.getDayOfMonth(), date.getMonthValue());
    }

    static String percent(Double ratio) {
        return ratio == null ? "—" : String.format(Locale.FRANCE, "%.2f %%", ratio * 100);
    }

    /** "+3", "−2", "=" against the week before. */
    static String delta(long now, long before) {
        long d = now - before;
        return d == 0 ? "=" : d > 0 ? "+" + d : "−" + (-d);
    }

    static String text(WeeklyReport r, String summary, String link) {
        var i = r.incidents();
        var out = new StringBuilder();
        out.append(summary).append("\n\n");
        out.append("Incidents : ")
                .append(i.opened())
                .append(" (")
                .append(delta(i.opened(), r.previous().opened()))
                .append(")")
                .append(", dont ")
                .append(i.critical())
                .append(" critiques, ")
                .append(i.stillOpen())
                .append(" encore ouverts\n");
        out.append("Prise en charge (médiane) : ")
                .append(duration(i.mttaSeconds()))
                .append('\n');
        out.append("Résolution (médiane) : ").append(duration(i.mttrSeconds())).append('\n');
        out.append("Requêtes : ")
                .append(r.traffic().requests())
                .append(", taux d'erreurs ")
                .append(percent(r.traffic().errorRate()))
                .append('\n');
        out.append("Déploiements : ").append(r.deployments()).append('\n');
        out.append("Nouvelles erreurs : ").append(r.errors().newGroups()).append('\n');
        out.append("\nRapport complet : ").append(link).append('\n');
        return out.toString();
    }

    static String html(WeeklyReport r, String summary, String link, String publicUrl) {
        var i = r.incidents();
        var p = r.previous();
        var out = new StringBuilder();
        out.append("<div style=\"font-family:Segoe UI,Arial,sans-serif;color:#0f172a;max-width:640px;margin:0 auto\">");
        out.append("<h2 style=\"margin:0 0 4px\">")
                .append(esc(r.organizationName()))
                .append("</h2>");
        out.append("<div style=\"color:#556274;margin-bottom:16px\">Rapport de la semaine du ")
                .append(day(r.weekStart()))
                .append(" au ")
                .append(day(r.weekEnd()))
                .append("</div>");
        out.append("<p style=\"background:#f1f4f9;border-radius:10px;padding:12px 14px;line-height:1.5\">")
                .append(esc(summary))
                .append("</p>");
        out.append("<table style=\"width:100%;border-collapse:collapse;margin:12px 0\">");
        row(out, "Incidents", i.opened() + " (" + delta(i.opened(), p.opened()) + ")");
        row(out, "dont critiques", String.valueOf(i.critical()));
        row(out, "Encore ouverts", String.valueOf(i.stillOpen()));
        row(
                out,
                "Prise en charge (médiane)",
                duration(i.mttaSeconds()) + " (avant : " + duration(p.mttaSeconds()) + ")");
        row(out, "Résolution (médiane)", duration(i.mttrSeconds()) + " (avant : " + duration(p.mttrSeconds()) + ")");
        row(
                out,
                "Requêtes",
                r.traffic().requests() + " — erreurs " + percent(r.traffic().errorRate()));
        row(out, "Déploiements", String.valueOf(r.deployments()));
        row(
                out,
                "Nouvelles erreurs",
                r.errors().newGroups()
                        + (r.errors().regressions() > 0 ? " (+" + r.errors().regressions() + " régressions)" : ""));
        out.append("</table>");
        if (!r.longest().isEmpty()) {
            out.append("<h3 style=\"margin:18px 0 6px\">Incidents les plus longs</h3><ul>");
            for (var l : r.longest()) {
                out.append("<li><a href=\"")
                        .append(publicUrl)
                        .append("/incidents/")
                        .append(l.id())
                        .append("\">#")
                        .append(l.id())
                        .append(' ')
                        .append(esc(l.title()))
                        .append("</a> — ")
                        .append(duration((double) l.durationSeconds()))
                        .append(l.resolved() ? "" : " (en cours)")
                        .append("</li>");
            }
            out.append("</ul>");
        }
        if (!r.errors().top().isEmpty()) {
            out.append("<h3 style=\"margin:18px 0 6px\">Erreurs les plus fréquentes</h3><ul>");
            for (var e : r.errors().top()) {
                out.append("<li><a href=\"")
                        .append(publicUrl)
                        .append("/errors/")
                        .append(e.id())
                        .append("\">")
                        .append(esc(e.title()))
                        .append("</a> — ")
                        .append(esc(e.service()))
                        .append(", ")
                        .append(e.occurrences())
                        .append(" fois")
                        .append(e.isNew() ? " (nouvelle)" : "")
                        .append("</li>");
            }
            out.append("</ul>");
        }
        if (!r.uptime().isEmpty()) {
            out.append("<h3 style=\"margin:18px 0 6px\">Disponibilité (vérifications externes)</h3><ul>");
            for (var u : r.uptime()) {
                out.append("<li>")
                        .append(esc(u.name()))
                        .append(" : ")
                        .append(percent(u.availability()))
                        .append("</li>");
            }
            out.append("</ul>");
        }
        out.append("<p style=\"margin-top:22px\"><a href=\"")
                .append(link)
                .append(
                        "\" style=\"background:#2563eb;color:#fff;padding:10px 16px;border-radius:8px;text-decoration:none\">")
                .append("Voir le rapport complet</a></p>");
        out.append(
                "<p style=\"color:#556274;font-size:12px\">Envoyé chaque lundi par IncidentRadar. Désactivable dans Organisation.</p>");
        out.append("</div>");
        return out.toString();
    }

    private static void row(StringBuilder out, String label, String value) {
        out.append("<tr><td style=\"padding:6px 0;color:#556274;border-bottom:1px solid #e2e8f0\">")
                .append(esc(label))
                .append(
                        "</td><td style=\"padding:6px 0;text-align:right;font-weight:600;border-bottom:1px solid #e2e8f0\">")
                .append(esc(value))
                .append("</td></tr>");
    }

    private static String esc(String s) {
        return s == null ? "" : HtmlUtils.htmlEscape(s);
    }
}
