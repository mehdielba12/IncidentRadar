import { Fragment } from "react";

const PLACEHOLDER = /<(n|id|hex|ip|email|url|value)>/g;

/** A grouped error's title, its placeholders (numbers, ids… that vary between occurrences) shown as such. */
export default function ErrorTitle({ title }: { title: string }) {
  const parts: (string | { name: string })[] = [];
  let last = 0;
  for (const m of title.matchAll(PLACEHOLDER)) {
    if (m.index > last) parts.push(title.slice(last, m.index));
    parts.push({ name: m[1] ?? "" });
    last = m.index + m[0].length;
  }
  if (last < title.length) parts.push(title.slice(last));
  return (
    <>
      {parts.map((p, i) =>
        typeof p === "string" ? (
          <Fragment key={i}>{p}</Fragment>
        ) : (
          <span key={i} className="placeholder-chip">
            {p.name}
          </span>
        ),
      )}
    </>
  );
}
