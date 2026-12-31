import { NextResponse, type NextRequest } from "next/server";

export function middleware(request: NextRequest) {
  const host = request.headers.get("host") ?? "";
  if (!/^127\.0\.0\.1(?::\d+)?$/i.test(host)) return NextResponse.next();

  const canonicalUrl = request.nextUrl.clone();
  canonicalUrl.hostname = "localhost";
  const port = host.match(/:(\d+)$/)?.[1];
  if (port) canonicalUrl.port = port;
  return NextResponse.redirect(canonicalUrl, 307);
}

export const config = { matcher: "/:path*" };