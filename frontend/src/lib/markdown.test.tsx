import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router";
import { describe, expect, it } from "vitest";
import { renderMarkdown } from "./markdown";

const html = (text: string) => renderToStaticMarkup(<MemoryRouter>{renderMarkdown(text)}</MemoryRouter>);

describe("assistant markdown", () => {
  it("renders paragraphs, lists, bold, code and incident links", () => {
    const out = html("**paiements** est en panne.\n\n- incident #42 ouvert\n- voir `StripeGateway.charge`\n\n1. Vérifier\n2. Revenir");
    expect(out).toBe(
      "<p><strong>paiements</strong> est en panne.</p>" +
        '<ul><li><a href="/incidents/42" data-discover="true">incident #42</a> ouvert</li><li>voir <code>StripeGateway.charge</code></li></ul>' +
        "<ol><li>Vérifier</li><li>Revenir</li></ol>",
    );
  });

  it("renders italics", () => {
    expect(html("la vérification *Passerelle* échoue")).toBe("<p>la vérification <em>Passerelle</em> échoue</p>");
  });

  it("never injects HTML", () => {
    expect(html("<img src=x onerror=alert(1)>")).toBe("<p>&lt;img src=x onerror=alert(1)&gt;</p>");
  });
});
