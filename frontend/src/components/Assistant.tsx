import { useMutation, useQuery } from "@tanstack/react-query";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { AiStatus } from "../api/types";
import { t, type MessageKey } from "../i18n";
import { renderMarkdown } from "../lib/markdown";
import { NavIcon } from "./Icons";

interface ChatMessage {
  role: "user" | "assistant";
  text: string;
  tools?: string[];
  error?: boolean;
}

interface ChatReply {
  text: string;
  model: string;
  toolCalls: { name: string; input: Record<string, unknown> }[];
}

const SUGGESTIONS: MessageKey[] = ["assistant.suggest.health", "assistant.suggest.night", "assistant.suggest.errors"];
/** Turns sent with each question (the API accepts 20). */
const HISTORY = 12;

let openListener: (() => void) | null = null;

/** Opens the assistant panel (command palette, keyboard shortcut). */
export function openAssistant() {
  openListener?.();
}

/** The chat assistant: a panel over every page, asking the API, which reads the organization's data with tools. */
export default function Assistant() {
  const [open, setOpen] = useState(false);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [draft, setDraft] = useState("");
  const status = useQuery({ queryKey: ["ai-status"], queryFn: () => api<AiStatus>("/api/ai/status"), enabled: open });
  const list = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);

  useEffect(() => {
    openListener = () => setOpen(true);
    return () => {
      openListener = null;
    };
  }, []);
  useEffect(() => {
    if (open) input.current?.focus();
  }, [open]);
  useEffect(() => {
    list.current?.scrollTo({ top: list.current.scrollHeight, behavior: "smooth" });
  }, [messages]);

  const ask = useMutation({
    mutationFn: (history: ChatMessage[]) =>
      api<ChatReply>("/api/assistant/chat", {
        method: "POST",
        body: {
          messages: history
            .filter((m) => !m.error)
            .slice(-HISTORY)
            .map((m) => ({ role: m.role, text: m.text.slice(0, 4000) })),
        },
      }),
    onSuccess: (reply) =>
      setMessages((m) => [...m, { role: "assistant", text: reply.text, tools: [...new Set(reply.toolCalls.map((c) => c.name))] }]),
    onError: (error) => setMessages((m) => [...m, { role: "assistant", text: error.message, error: true }]),
  });

  function send(text: string) {
    const question = text.trim();
    if (!question || ask.isPending) return;
    const history = [...messages, { role: "user" as const, text: question }];
    // The API wants the conversation to start with a question.
    while (history.length && history[0]!.role !== "user") history.shift();
    setMessages(history);
    setDraft("");
    ask.mutate(history);
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    send(draft);
  }

  const disabled = status.data && !status.data.enabled;
  return (
    <>
      {!open && (
        <button className="assistant-fab" onClick={() => setOpen(true)} aria-label={t("assistant.open")}>
          <NavIcon name="assistant" size={20} />
          <span>{t("assistant.title")}</span>
        </button>
      )}
      {open && (
        <aside className="assistant-panel" role="dialog" aria-label={t("assistant.title")}>
          <header className="assistant-head">
            <NavIcon name="assistant" size={18} />
            <strong>{t("assistant.title")}</strong>
            <span className="spacer" />
            {messages.length > 0 && (
              <button className="link" onClick={() => setMessages([])} disabled={ask.isPending}>
                {t("assistant.clear")}
              </button>
            )}
            <button className="icon-button" onClick={() => setOpen(false)} aria-label={t("common.close")}>
              ✕
            </button>
          </header>
          <div className="assistant-messages" ref={list} aria-live="polite">
            {messages.length === 0 && (
              <div className="assistant-intro">
                <p>{disabled ? t("assistant.disabled") : t("assistant.intro")}</p>
                {!disabled && (
                  <div className="assistant-suggestions">
                    {SUGGESTIONS.map((key) => (
                      <button key={key} onClick={() => send(t(key))}>
                        {t(key)}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            )}
            {messages.map((m, i) => (
              <div key={i} className={`assistant-msg ${m.role}${m.error ? " error" : ""}`}>
                {m.role === "assistant" && !m.error ? renderMarkdown(m.text) : m.text}
                {m.tools && m.tools.length > 0 && (
                  <div className="assistant-tools">
                    {t("assistant.consulted")}{" "}
                    {m.tools.map((name) => (
                      <span key={name} className="badge neutral plain">
                        {t(`assistant.tool.${name}` as MessageKey)}
                      </span>
                    ))}
                  </div>
                )}
              </div>
            ))}
            {ask.isPending && (
              <div className="assistant-msg assistant thinking" aria-label={t("assistant.thinking")}>
                <span className="dot" />
                <span className="dot" />
                <span className="dot" />
              </div>
            )}
          </div>
          <form className="assistant-input" onSubmit={submit}>
            <textarea
              ref={input}
              rows={2}
              maxLength={4000}
              value={draft}
              disabled={disabled}
              onChange={(e) => setDraft(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault();
                  send(draft);
                }
                if (e.key === "Escape") setOpen(false);
              }}
              placeholder={t("assistant.placeholder")}
              aria-label={t("assistant.placeholder")}
            />
            <button className="primary" type="submit" disabled={disabled || ask.isPending || !draft.trim()}>
              {t("assistant.send")}
            </button>
          </form>
          <div className="assistant-foot meta">{t("assistant.foot")}</div>
        </aside>
      )}
    </>
  );
}
