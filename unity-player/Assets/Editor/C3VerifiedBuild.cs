// Editor-only build runner. It is copied ONLY into a disposable C3 clone after release approval.
using System;
using System.Collections.Generic;
using System.Reflection;
using UnityEngine;

namespace Kivotos.Editor
{
    public static class C3VerifiedBuild
    {
        public static void Run()
        {
            var declared = Environment.GetEnvironmentVariable("KIVOTOS_C3_EDITOR_FIXTURES");
            if (string.IsNullOrWhiteSpace(declared))
                throw new InvalidOperationException("C3 release did not declare any Editor contract fixture.");
            var fixtures = declared.Split(';');
            if (fixtures.Length < 1 || fixtures.Length > 6)
                throw new InvalidOperationException("C3 fixture count outside the reviewed range.");
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (var entry in fixtures)
            {
                var part = entry.LastIndexOf('.');
                if (part <= 0 || part == entry.Length - 1 ||
                    !entry.StartsWith("Kivotos.", StringComparison.Ordinal) || !seen.Add(entry))
                    throw new InvalidOperationException("C3 fixture identity was invalid or duplicate.");
                var typeName = entry.Substring(0, part);
                var first = typeof(C3VerifiedBuild).Assembly.GetType(typeName, false, false);
                var second = typeof(Kivotos.CutInPlayer).Assembly.GetType(typeName, false, false);
                if (first != null && second != null && first != second)
                    throw new InvalidOperationException("C3 fixture type was ambiguous across Editor and Player assemblies.");
                var type = first ?? second;
                var method = type?.GetMethod(entry.Substring(part + 1),
                    BindingFlags.Public | BindingFlags.Static | BindingFlags.DeclaredOnly,
                    null, Type.EmptyTypes, null);
                if (method == null || method.ContainsGenericParameters || method.ReturnType != typeof(void))
                    throw new InvalidOperationException("C3 fixture was not exactly public static void(): " + entry);
                Debug.Log("KIVOTOS_C3_EDITOR_FIXTURE_BEGIN " + entry);
                try { method.Invoke(null, null); }
                catch (TargetInvocationException error)
                {
                    throw new InvalidOperationException("C3 fixture failed: " + entry, error.InnerException ?? error);
                }
                Debug.Log("KIVOTOS_C3_EDITOR_FIXTURE_RETURNED " + entry);
            }
            AndroidExport.Build();
            Debug.Log("KIVOTOS_C3_ANDROID_EXPORT_AFTER_FIXTURES");
        }
    }
}
