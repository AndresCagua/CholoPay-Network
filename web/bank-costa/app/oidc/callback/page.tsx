"use client";
import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { completeCustomerCallback } from "../../customer-session";
export default function OidcCallback() {
  const [error, setError] = useState(false);
  const router = useRouter();
  useEffect(() => { void completeCustomerCallback().then(() => router.replace("/")).catch(() => setError(true)); }, [router]);
  return <main role={error ? "alert" : "status"}>{error ? "No se pudo completar el inicio de sesión." : "Completando el inicio de sesión…"}</main>;
}
