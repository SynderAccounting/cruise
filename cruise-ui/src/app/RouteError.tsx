import { isRouteErrorResponse, useRouteError } from "react-router-dom";

/**
 * What a route shows when rendering it throws: the data router catches the error before the app's ErrorBoundary would,
 * so this is the same "Something went wrong" with a way back — a reload, since the router keeps the failed state.
 */
export function RouteError() {
  const error = useRouteError();
  const message = isRouteErrorResponse(error) ? `${error.status} ${error.statusText}` : error instanceof Error ? error.message : String(error);

  return (
    <div className="p-8 text-center">
      <h2 className="text-xl font-bold text-red-700 mb-2">Something went wrong</h2>
      <p className="text-gray-600 text-sm mb-4">{message}</p>
      <button
        type="button"
        onClick={() => window.location.reload()}
        className="px-4 py-2 bg-blue-600 text-white text-sm rounded-lg hover:bg-blue-700 dark:hover:bg-blue-500"
      >
        Try again
      </button>
    </div>
  );
}
