import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./app/App";
import "./index.css";
// Applies the stored theme to <html> and starts following the device's: before the first render.
import "./shared/theme/appearance";
// Follows the account the browser's other tabs sign in and out of, and checks a page the back-forward cache brings back.
import "./shared/accountChange";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>
);
