// Ponte mínima entre o REVOLKOV VAULT (Java) e o Windows Hello (KeyCredentialManager).
// Ver HelloUnlock / WindowsHelloBridge no app. Compilar com build-hello.ps1
// (usa o csc do .NET Framework que já vem no Windows; nada a baixar).
//
// Uso: revolkov-hello available
//      revolkov-hello create <nome>    (cria/recria a chave e assina o desafio)
//      revolkov-hello sign <nome>
//      revolkov-hello remove <nome>
// O desafio vem em Base64 pela entrada padrão (create/sign). Resposta numa
// linha: "OK ..." ou "ERR <motivo>". Código de saída 0 = OK.
using System;
using System.Runtime.InteropServices;
using System.Threading;
using Windows.Foundation;
using Windows.Security.Credentials;
using Windows.Security.Cryptography;
using Windows.Storage.Streams;

static class HelloHelper
{
    static int Main(string[] args)
    {
        try
        {
            string cmd = args.Length > 0 ? args[0] : "";
            if (cmd == "available")
            {
                bool ok = Wait(KeyCredentialManager.IsSupportedAsync());
                Console.WriteLine(ok ? "OK yes" : "OK no");
                return 0;
            }
            if (args.Length < 2) { Console.WriteLine("ERR usage"); return 2; }
            string name = args[1];
            if (cmd == "create" || cmd == "sign")
            {
                BringPromptToFront();
                string line = Console.In.ReadLine();
                byte[] challenge = Convert.FromBase64String(line == null ? "" : line.Trim());
                KeyCredentialRetrievalResult got = cmd == "create"
                    ? Wait(KeyCredentialManager.RequestCreateAsync(name, KeyCredentialCreationOption.ReplaceExisting))
                    : Wait(KeyCredentialManager.OpenAsync(name));
                if (got.Status != KeyCredentialStatus.Success) return Report(got.Status, null);
                IBuffer data = CryptographicBuffer.CreateFromByteArray(challenge);
                KeyCredentialOperationResult signed = Wait(got.Credential.RequestSignAsync(data));
                if (signed.Status != KeyCredentialStatus.Success) return Report(signed.Status, null);
                byte[] signature;
                CryptographicBuffer.CopyToByteArray(signed.Result, out signature);
                Console.WriteLine("OK " + Convert.ToBase64String(signature));
                return 0;
            }
            if (cmd == "remove")
            {
                Wait(KeyCredentialManager.DeleteAsync(name));
                Console.WriteLine("OK removed");
                return 0;
            }
            Console.WriteLine("ERR usage");
            return 2;
        }
        catch (Exception e)
        {
            Exception inner = e is AggregateException && e.InnerException != null ? e.InnerException : e;
            Console.WriteLine("ERR exception " + inner.GetType().Name);
            return 1;
        }
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindow(string cls, string title);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);

    // A janela do Windows Hello ("Segurança do Windows") abre atrás da janela do
    // app, porque quem a pede é este auxiliar, sem janela própria. Como o
    // auxiliar foi aberto pelo app (que está na frente), o Windows deixa que ele
    // traga a janela do Hello para a frente. Faz isso uma vez para cada janela
    // que aparecer ("create" pode mostrar duas); se a pessoa trocar de janela
    // depois, não insiste. A busca acaba junto com o auxiliar.
    static void BringPromptToFront()
    {
        Thread t = new Thread(() =>
        {
            IntPtr handled = IntPtr.Zero;
            while (true)
            {
                IntPtr h = FindWindow("Credential Dialog Xaml Host", null);
                if (h != IntPtr.Zero && h != handled && IsWindowVisible(h))
                {
                    if (GetForegroundWindow() != h) SetForegroundWindow(h);
                    if (GetForegroundWindow() == h) handled = h;
                }
                Thread.Sleep(100);
            }
        });
        t.IsBackground = true;
        t.Start();
    }

    // Espera uma operação assíncrona do Windows terminar (sem System.Runtime.WindowsRuntime).
    static T Wait<T>(IAsyncOperation<T> op)
    {
        using (ManualResetEvent done = new ManualResetEvent(false))
        {
            op.Completed = (info, status) => done.Set();
            if (op.Status == AsyncStatus.Started) done.WaitOne();
            if (op.Status == AsyncStatus.Error) throw new InvalidOperationException("HRESULT " + op.ErrorCode.HResult);
            return op.GetResults();
        }
    }

    static void Wait(IAsyncAction op)
    {
        using (ManualResetEvent done = new ManualResetEvent(false))
        {
            op.Completed = (info, status) => done.Set();
            if (op.Status == AsyncStatus.Started) done.WaitOne();
            if (op.Status == AsyncStatus.Error) throw new InvalidOperationException("HRESULT " + op.ErrorCode.HResult);
            op.GetResults();
        }
    }

    static int Report(KeyCredentialStatus status, string okText)
    {
        if (status == KeyCredentialStatus.Success)
        {
            Console.WriteLine(okText);
            return 0;
        }
        // NotFound, UserCanceled, UserPrefersPassword, SecurityDeviceLocked, UnknownError...
        Console.WriteLine("ERR " + status);
        return 1;
    }
}
