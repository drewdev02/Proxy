// Arranque de ProxyUCI.exe: un ejecutable que lleva dentro, comprimidos, la Java recortada y la app.
//
// La primera vez descomprime todo en una carpeta con el número de versión; las siguientes arranca directo.
// Después ejecuta `javaw.exe -jar app.jar` y espera a que termine, devolviendo su código de salida (el motor
// elevado lo necesita: PowerShell espera a este proceso).
//
// Se compila con el csc.exe que trae Windows (.NET Framework 4.x), de modo que el usuario no instala nada.
// Ese compilador es C# 5: nada de interpolación de cadenas ni de `?.`.
//
// Al arrancar la app (no el motor) deja también un acceso directo «ProxyUCI» en el menú Inicio con la identidad de la app
// (AppUserModelID, la misma que declara WindowsAppIdentity.kt): así Windows atribuye a ProxyUCI, con su icono, las
// notificaciones y el botón de la barra de tareas, en lugar de a Java. Si no se puede crear, la app arranca igual.
//
// Seguridad: el motor se ejecuta como Administrador, y no debe ejecutar archivos que un usuario sin privilegios
// pueda sustituir. Por eso un proceso elevado extrae y ejecuta desde %ProgramFiles%\ProxyUCI (solo escribible
// por administradores) y uno normal lo hace desde %LOCALAPPDATA%\ProxyUCI. La ubicación no se puede cambiar con
// variables de entorno ni con argumentos.

using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;

namespace ProxyUci
{
    internal static class Launcher
    {
        private const string PayloadResource = "payload.zip";
        private const string IdResource = "payload.id";
        private const string CompleteMarker = ".complete";
        private const string EngineFlag = "--engine";

        /// <summary>Tiene que coincidir con WindowsAppIdentity.ID (desktopApp/src/WindowsAppIdentity.kt).</summary>
        private const string AppUserModelId = "org.uci.proxy.desktop";

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern int MessageBoxW(IntPtr window, string text, string caption, uint type);

        private static int Main(string[] args)
        {
            bool engine = Array.IndexOf(args, EngineFlag) >= 0;
            try
            {
                return Run(args);
            }
            catch (Exception error)
            {
                string log = Path.Combine(Path.GetTempPath(), "ProxyUCI-launcher.log");
                try
                {
                    File.WriteAllText(log, error.ToString());
                }
                catch (Exception)
                {
                    // Sin dónde escribir: el mensaje de abajo es lo único que queda.
                }
                // El motor corre oculto: un cuadro de diálogo ahí no lo vería nadie y lo dejaría colgado.
                if (!engine)
                {
                    MessageBoxW(IntPtr.Zero, "ProxyUCI no pudo arrancar:\n" + error.Message + "\n\nDetalle: " + log, "ProxyUCI", 0x10);
                }
                return 1;
            }
        }

        private static int Run(string[] args)
        {
            Assembly self = Assembly.GetExecutingAssembly();
            string exe = self.Location;
            string id = ReadResourceText(self, IdResource).Trim().Substring(0, 16);

            Environment.SpecialFolder baseFolder = IsElevated()
                ? Environment.SpecialFolder.ProgramFiles
                : Environment.SpecialFolder.LocalApplicationData;
            string root = Path.Combine(Environment.GetFolderPath(baseFolder), "ProxyUCI", "app");
            string dir = Path.Combine(root, id);

            if (!File.Exists(Path.Combine(dir, CompleteMarker)))
            {
                Extract(self, root, dir);
            }

            // El motor corre elevado y oculto: el acceso directo es cosa de la app que ve la persona.
            if (Array.IndexOf(args, EngineFlag) < 0 && !IsElevated())
            {
                StartMenuShortcut.Ensure(exe, AppUserModelId);
            }

            StringBuilder command = new StringBuilder();
            command.Append(Quote("-Dproxyuci.launcher=" + exe));
            command.Append(" --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -jar ");
            command.Append(Quote(Path.Combine(dir, "app.jar")));
            foreach (string argument in args)
            {
                command.Append(' ').Append(Quote(argument));
            }

            ProcessStartInfo start = new ProcessStartInfo();
            start.FileName = Path.Combine(dir, "runtime", "bin", "javaw.exe");
            start.Arguments = command.ToString();
            start.WorkingDirectory = dir;
            start.UseShellExecute = false;
            start.CreateNoWindow = true;
            using (Process java = Process.Start(start))
            {
                java.WaitForExit();
                return java.ExitCode;
            }
        }

        /// <summary>
        /// Descomprime el contenido en una carpeta temporal y la renombra de golpe: si el proceso muere a mitad,
        /// nunca queda una carpeta a medias que parezca completa.
        /// </summary>
        private static void Extract(Assembly self, string root, string dir)
        {
            Directory.CreateDirectory(root);
            string temp = dir + ".tmp-" + Guid.NewGuid().ToString("N");
            Directory.CreateDirectory(temp);
            try
            {
                string tempPrefix = Path.GetFullPath(temp) + Path.DirectorySeparatorChar;
                using (Stream payload = self.GetManifestResourceStream(PayloadResource))
                using (ZipArchive zip = new ZipArchive(payload, ZipArchiveMode.Read))
                {
                    foreach (ZipArchiveEntry entry in zip.Entries)
                    {
                        string name = entry.FullName.Replace('/', Path.DirectorySeparatorChar);
                        string target = Path.GetFullPath(Path.Combine(temp, name));
                        // Una entrada con «..» no puede escribir fuera de la carpeta.
                        if (!target.StartsWith(tempPrefix, StringComparison.OrdinalIgnoreCase))
                        {
                            throw new InvalidDataException("Entrada fuera del destino: " + entry.FullName);
                        }
                        if (name.EndsWith(Path.DirectorySeparatorChar.ToString()))
                        {
                            Directory.CreateDirectory(target);
                            continue;
                        }
                        Directory.CreateDirectory(Path.GetDirectoryName(target));
                        entry.ExtractToFile(target, true);
                    }
                }
                File.WriteAllText(Path.Combine(temp, CompleteMarker), "ok");
                try
                {
                    Directory.Move(temp, dir);
                }
                catch (IOException)
                {
                    // Otro arranque simultáneo terminó antes; vale su carpeta si está completa.
                    if (!File.Exists(Path.Combine(dir, CompleteMarker)))
                    {
                        throw;
                    }
                }
            }
            finally
            {
                if (Directory.Exists(temp))
                {
                    try
                    {
                        Directory.Delete(temp, true);
                    }
                    catch (IOException)
                    {
                        // Se limpiará a mano; no impide arrancar.
                    }
                }
            }
        }

        internal static void LogNonFatal(string what, Exception error)
        {
            try
            {
                File.AppendAllText(Path.Combine(Path.GetTempPath(), "ProxyUCI-launcher.log"), what + ": " + error + Environment.NewLine);
            }
            catch (Exception)
            {
                // Sin dónde escribir: no impide arrancar.
            }
        }

        private static bool IsElevated()
        {
            using (WindowsIdentity identity = WindowsIdentity.GetCurrent())
            {
                return new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator);
            }
        }

        private static string ReadResourceText(Assembly assembly, string name)
        {
            using (Stream stream = assembly.GetManifestResourceStream(name))
            using (StreamReader reader = new StreamReader(stream, Encoding.UTF8))
            {
                return reader.ReadToEnd();
            }
        }

        /// <summary>Entrecomilla un argumento con las reglas de la línea de órdenes de Windows.</summary>
        private static string Quote(string argument)
        {
            if (argument.Length > 0 && argument.IndexOfAny(new char[] { ' ', '\t', '"' }) < 0)
            {
                return argument;
            }
            StringBuilder quoted = new StringBuilder("\"");
            int backslashes = 0;
            foreach (char c in argument)
            {
                if (c == '\\')
                {
                    backslashes++;
                    continue;
                }
                if (c == '"')
                {
                    // Las barras antes de una comilla se duplican, y la comilla se escapa.
                    quoted.Append('\\', backslashes * 2 + 1).Append('"');
                }
                else
                {
                    quoted.Append('\\', backslashes).Append(c);
                }
                backslashes = 0;
            }
            // Las barras del final se duplican para no escapar la comilla de cierre.
            quoted.Append('\\', backslashes * 2).Append('"');
            return quoted.ToString();
        }
    }

    /// <summary>
    /// El acceso directo del menú Inicio, con la identidad de la app. Se crea o se rehace si falta, si apunta a otro
    /// ejecutable (la persona movió el .exe) o si no lleva la identidad.
    /// </summary>
    internal static class StartMenuShortcut
    {
        internal static void Ensure(string exe, string appUserModelId)
        {
            try
            {
                string programs = Environment.GetFolderPath(Environment.SpecialFolder.Programs);
                string path = Path.Combine(programs, "ProxyUCI.lnk");
                if (File.Exists(path) && Matches(path, exe, appUserModelId))
                {
                    return;
                }
                IShellLinkW link = (IShellLinkW)new CShellLink();
                link.SetPath(exe);
                link.SetWorkingDirectory(Path.GetDirectoryName(exe));
                link.SetIconLocation(exe, 0);
                link.SetDescription("ProxyUCI");
                IPropertyStore store = (IPropertyStore)link;
                PropertyKey key = PropertyKey.AppUserModelId;
                PropVariant value = PropVariant.FromString(appUserModelId);
                try
                {
                    store.SetValue(ref key, ref value);
                    store.Commit();
                }
                finally
                {
                    value.Clear();
                }
                ((System.Runtime.InteropServices.ComTypes.IPersistFile)link).Save(path, true);
            }
            catch (Exception error)
            {
                Launcher.LogNonFatal("Acceso directo del menú Inicio", error);
            }
        }

        /// <summary>Si el acceso directo que hay ya apunta a [exe] con la identidad [appUserModelId].</summary>
        private static bool Matches(string path, string exe, string appUserModelId)
        {
            IShellLinkW link = (IShellLinkW)new CShellLink();
            ((System.Runtime.InteropServices.ComTypes.IPersistFile)link).Load(path, 0);
            StringBuilder target = new StringBuilder(1024);
            link.GetPath(target, target.Capacity, IntPtr.Zero, 0);
            if (!string.Equals(target.ToString(), exe, StringComparison.OrdinalIgnoreCase))
            {
                return false;
            }
            IPropertyStore store = (IPropertyStore)link;
            PropertyKey key = PropertyKey.AppUserModelId;
            PropVariant value;
            store.GetValue(ref key, out value);
            try
            {
                return value.AsString() == appUserModelId;
            }
            finally
            {
                value.Clear();
            }
        }

        [ComImport, Guid("00021401-0000-0000-C000-000000000046")]
        private class CShellLink
        {
        }

        [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("000214F9-0000-0000-C000-000000000046")]
        private interface IShellLinkW
        {
            void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder file, int maxPath, IntPtr findData, uint flags);
            void GetIDList(out IntPtr idList);
            void SetIDList(IntPtr idList);
            void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder name, int maxName);
            void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string name);
            void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder dir, int maxPath);
            void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string dir);
            void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder args, int maxPath);
            void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string args);
            void GetHotkey(out short hotkey);
            void SetHotkey(short hotkey);
            void GetShowCmd(out int showCmd);
            void SetShowCmd(int showCmd);
            void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder iconPath, int iconPathMax, out int icon);
            void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string iconPath, int icon);
            void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string pathRel, int reserved);
            void Resolve(IntPtr window, int flags);
            void SetPath([MarshalAs(UnmanagedType.LPWStr)] string file);
        }

        [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99")]
        private interface IPropertyStore
        {
            void GetCount(out uint count);
            void GetAt(uint index, out PropertyKey key);
            void GetValue(ref PropertyKey key, out PropVariant value);
            void SetValue(ref PropertyKey key, ref PropVariant value);
            void Commit();
        }

        [StructLayout(LayoutKind.Sequential, Pack = 4)]
        private struct PropertyKey
        {
            private Guid formatId;
            private uint propertyId;

            /// <summary>System.AppUserModel.ID.</summary>
            internal static PropertyKey AppUserModelId
            {
                get
                {
                    PropertyKey key = new PropertyKey();
                    key.formatId = new Guid("9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3");
                    key.propertyId = 5;
                    return key;
                }
            }
        }

        /// <summary>Un PROPVARIANT de texto (VT_LPWSTR): lo único que hace falta para la identidad.</summary>
        [StructLayout(LayoutKind.Explicit)]
        private struct PropVariant
        {
            private const ushort VtLpwstr = 31;

            [FieldOffset(0)] private ushort valueType;
            [FieldOffset(8)] private IntPtr pointer;

            internal static PropVariant FromString(string text)
            {
                PropVariant value = new PropVariant();
                value.valueType = VtLpwstr;
                value.pointer = Marshal.StringToCoTaskMemUni(text);
                return value;
            }

            internal string AsString()
            {
                return valueType == VtLpwstr ? Marshal.PtrToStringUni(pointer) : null;
            }

            internal void Clear()
            {
                PropVariantClear(ref this);
            }

            [DllImport("ole32.dll")]
            private static extern int PropVariantClear(ref PropVariant value);
        }
    }
}
