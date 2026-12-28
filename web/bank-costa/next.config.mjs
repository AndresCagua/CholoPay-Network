/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "standalone",
  async rewrites() {
    const bankApiOrigin = process.env.BANK_API_ORIGIN ?? "http://bank-core:8080";
    return [
      { source: "/api/v1/accounts/:path*", destination: `${bankApiOrigin}/v1/accounts/:path*` },
      { source: "/api/v1/transfers", destination: `${bankApiOrigin}/v1/transfers` },
      { source: "/api/v1/qr/:path*", destination: `${bankApiOrigin}/v1/qr/:path*` },
      { source: "/api/v1/keys/:path*", destination: `${bankApiOrigin}/v1/keys/:path*` },
    ];
  },
};

export default nextConfig;
