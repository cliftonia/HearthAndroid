package app.hearth.domain

/**
 * How a shared chat's page looks: the app's own paper, ink and pine, light or dark as the reader's device is, and
 * always light on paper.
 *
 * The style sheet is written into the page. It names no font file and no address, only the fonts a device already
 * has. The dark colours are for a screen alone, so a printed page and a PDF are always light.
 */
internal val conversationHtmlStyles = """
    :root { --paper: #F3F5F1; --card: #FFFFFF; --bubble: #E6EBE5; --line: #DDE2DC; --ink: #18211E; --mute: #5F6A65; --pine: #2C6B5A; }
    @media screen and (prefers-color-scheme: dark) {
      :root { --paper: #121715; --card: #1B2220; --bubble: #232C29; --line: #2A3330; --ink: #E9EEEA; --mute: #8B9691; --pine: #6FC2A8; }
    }
    body { margin: 0 auto; padding: 24px 20px; max-width: 46rem; background: var(--paper); color: var(--ink);
      font: 16px/1.55 -apple-system, system-ui, "Segoe UI", Roboto, sans-serif; overflow-wrap: anywhere; }
    h1 { margin: 0; font-size: 1.6em; line-height: 1.25; }
    h2 { margin: 0 0 6px; font-size: 0.8em; color: var(--mute); text-transform: uppercase; letter-spacing: 0.06em; }
    h3, h4, h5, h6 { margin: 1.2em 0 0.4em; line-height: 1.3; break-after: avoid; }
    h3 { font-size: 1.25em; }
    h4 { font-size: 1.1em; }
    h5, h6 { font-size: 1em; }
    p, ul, ol, pre, blockquote, figure, .table { margin: 0 0 0.8em; }
    .date, footer, .file, .left-out, h3.sources, ol.sources, ul.sources { color: var(--mute); font-size: 0.85em; }
    header { margin-bottom: 24px; }
    footer { margin-top: 24px; padding-top: 12px; border-top: 1px solid var(--line); }
    .message { margin-bottom: 20px; }
    .message > :last-child { margin-bottom: 0; }
    .user { padding: 12px 14px; background: var(--bubble); border-radius: 14px; }
    a { color: var(--pine); }
    code { font: 0.9em ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
    pre { padding: 12px 14px; background: var(--card); border: 1px solid var(--line); border-radius: 10px; white-space: pre-wrap; }
    blockquote { padding-left: 12px; border-left: 3px solid var(--line); color: var(--mute); }
    blockquote p { margin: 0; }
    .table { overflow-x: auto; }
    table { border-collapse: collapse; }
    th, td { padding: 6px 10px; border: 1px solid var(--line); text-align: left; vertical-align: top; }
    .math { text-align: center; font-family: "Times New Roman", serif; font-size: 1.1em; }
    hr { border: 0; border-top: 1px solid var(--line); margin: 1.2em 0; }
    img { display: block; max-width: 100%; max-height: 80vh; border-radius: 10px; break-inside: avoid; }
    h3.sources { margin: 0.8em 0 0.2em; font-weight: 600; }
    .file::before { content: "\1F4CE\00A0"; }
    @media print {
      body { max-width: none; padding: 0; background: #FFFFFF; font-size: 11pt; }
      img { max-height: 8in; }
      pre, blockquote, tr { break-inside: avoid; }
    }
""".trimIndent()
