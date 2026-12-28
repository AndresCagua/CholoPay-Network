/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "standalone",
  async rewrites() {
    const bankApiOrigin = process.env.BANK_API_ORIGIN ?? "http://bank-core:8080";
    return [{ source: "/api/:path*", destination: `${bankApiOrigin}/:path*` }];
  },
};

export default nextConfig;
