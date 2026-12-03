import { createContext, memo, useContext, useMemo, type ReactNode } from "react";
import { Image as ImageIcon } from "lucide-react";
import ReactMarkdown, { type Components } from "react-markdown";
import remarkGfm from "remark-gfm";
import { Tooltip } from "./Tooltip";

/** Whether what is being drawn is inside a link already: a picture there is the link's text, not a second link. */
const InsideLink = createContext(false);

/** What the reader is told about a picture that was not loaded. */
const NOT_LOADED = "A picture on another site: Cruise does not load it. Open it in a new tab.";

/**
 * [src] as the address of another site's picture — http or https, not this portal's own — or null: an address of the
 * portal's own, one that cannot be read, any other scheme.
 */
function otherSite(src: string): URL | null {
  try {
    const url = new URL(src, window.location.href);
    if (url.protocol !== "http:" && url.protocol !== "https:") return null;
    return url.origin === window.location.origin ? null : url;
  } catch {
    return null;
  }
}

/**
 * A picture the text references, when its caller draws none itself. It is never loaded: the text may be an agent's, and a
 * picture's address is a request the reader's browser makes by itself — to whatever server the text names, with whatever
 * the text wrote into the address. One on another site is a link the reader may open, named by its caption and its host;
 * any other is its caption alone.
 */
function Picture({ src, alt }: { src: string; alt: string }) {
  const insideLink = useContext(InsideLink);
  const url = otherSite(src);
  const caption = alt.trim();
  if (!url) return <>{caption}</>;
  const name = caption ? `${caption} (${url.host})` : url.host;
  const label = (
    <span className="inline-flex items-center gap-1 align-baseline">
      <ImageIcon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      {name}
    </span>
  );
  if (insideLink) return label;
  return (
    <Tooltip content={NOT_LOADED}>
      <a href={url.href} target="_blank" rel="noopener noreferrer" className="text-blue-700 hover:underline">
        {label}
      </a>
    </Tooltip>
  );
}

const REMARK_PLUGINS = [remarkGfm];

/** How each element is drawn, but pictures and links, which depend on the caller: the same for every document. */
const ELEMENTS: Components = {
  h1: (p) => <h1 className="text-2xl font-bold text-gray-900 mt-4 mb-3" {...p} />,
  h2: (p) => <h2 className="text-xl font-semibold text-gray-900 mt-5 mb-2 pb-1 border-b border-gray-100" {...p} />,
  h3: (p) => <h3 className="text-base font-semibold text-gray-800 mt-4 mb-2" {...p} />,
  h4: (p) => <h4 className="text-sm font-semibold text-gray-800 mt-3 mb-1.5" {...p} />,
  p: (p) => <p className="text-sm text-gray-700 leading-relaxed mb-3" {...p} />,
  ul: (p) => <ul className="list-disc pl-6 mb-3 space-y-1 text-sm text-gray-700" {...p} />,
  ol: (p) => <ol className="list-decimal pl-6 mb-3 space-y-1 text-sm text-gray-700" {...p} />,
  li: (p) => <li className="leading-relaxed" {...p} />,
  code: ({ className, children, ...rest }) => {
    const isBlock = className?.includes("language-");
    if (isBlock) {
      return (
        <code className={`${className ?? ""} text-xs`} {...rest}>
          {children}
        </code>
      );
    }
    return (
      <code className="px-1 py-0.5 rounded bg-gray-100 text-pink-700 font-mono text-[0.85em]" {...rest}>
        {children}
      </code>
    );
  },
  pre: (p) => <pre className="mb-3 p-3 rounded-lg bg-terminal text-terminal-fg overflow-x-auto text-xs font-mono leading-relaxed" {...p} />,
  blockquote: (p) => <blockquote className="border-l-4 border-gray-200 pl-4 my-3 text-sm text-gray-600 italic" {...p} />,
  table: (p) => (
    <div className="relative overflow-x-auto mb-3">
      <table className="min-w-full text-sm border border-gray-200" {...p} />
    </div>
  ),
  th: (p) => <th className="px-3 py-1.5 bg-gray-50 border border-gray-200 text-left font-semibold text-gray-700" {...p} />,
  td: (p) => <td className="px-3 py-1.5 border border-gray-200 text-gray-700" {...p} />,
  hr: () => <hr className="my-5 border-gray-200" />,
};

/**
 * Shared "beautiful" markdown renderer. Styling lives here so every markdown
 * surface (HowToUseModal, document preview, …) looks identical. There is no
 * @tailwindcss/typography plugin in this project, so styles are applied via a
 * react-markdown `components` map. Callers provide their own container.
 *
 * No picture is loaded unless the caller draws it ([renderImage]) — see [Picture].
 *
 * The text is parsed again only when what it is given changes: a page that redraws itself (a chat as a reply streams in,
 * a timer ticking) does not parse every document on it again.
 */
export const Markdown = memo(function Markdown({
  content,
  renderImage,
  onLink,
}: {
  content: string;
  /** Draws a picture the document references — for one that needs the API's token to load. Without it none is loaded. */
  renderImage?: (src: string, alt: string) => ReactNode;
  /** A link the caller opens itself, such as a file beside the document: true when it did, and the browser stays put. */
  onLink?: (href: string) => boolean;
}) {
  const components = useMemo<Components>(
    () => ({
      ...ELEMENTS,
      img: ({ src, alt }) =>
        renderImage ? <>{renderImage(String(src ?? ""), alt ?? "")}</> : <Picture src={String(src ?? "")} alt={alt ?? ""} />,
      a: (p) => (
        <InsideLink.Provider value={true}>
          <a
            target="_blank"
            rel="noopener noreferrer"
            className="text-blue-700 hover:underline"
            {...p}
            onClick={(e) => {
              if (p.href && onLink?.(p.href)) e.preventDefault();
            }}
          />
        </InsideLink.Provider>
      ),
    }),
    [renderImage, onLink],
  );
  return (
    <ReactMarkdown remarkPlugins={REMARK_PLUGINS} components={components}>
      {content}
    </ReactMarkdown>
  );
});
