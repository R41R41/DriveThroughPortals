package com.renderingportal.client.world;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Development aid: finds a chain of references from a root object to {@code target} (breadth first), to see what
 * keeps a dropped level alive. Looks into fields of game classes and into the usual collections.
 */
final class RemoteLeakFinder {
	private RemoteLeakFinder() {
	}

	static String find(Object root, Object target, int maxObjects) {
		IdentityHashMap<Object, Object[]> parent = new IdentityHashMap<>(); // object -> {parent, description}
		ArrayDeque<Object> queue = new ArrayDeque<>();
		parent.put(root, new Object[] {null, "root"});
		queue.add(root);
		java.util.Set<Class<?>> staticsDone = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		int visited = 0;
		while (!queue.isEmpty() && visited < maxObjects) {
			Object o = queue.poll();
			visited++;
			List<Object[]> children = new ArrayList<>();
			collect(o, children, staticsDone);
			for (Object[] c : children) {
				Object child = c[0];
				if (child == null || parent.containsKey(child)) {
					continue;
				}
				parent.put(child, new Object[] {o, c[1]});
				if (child == target) {
					return path(parent, child);
				}
				queue.add(child);
			}
		}
		return "no path found (visited " + visited + ")";
	}

	private static String path(IdentityHashMap<Object, Object[]> parent, Object end) {
		List<String> parts = new ArrayList<>();
		Object cur = end;
		while (cur != null) {
			Object[] p = parent.get(cur);
			parts.add(cur.getClass().getName() + " via " + p[1]);
			cur = p[0];
		}
		StringBuilder sb = new StringBuilder();
		for (int i = parts.size() - 1; i >= 0; i--) {
			sb.append("\n    ").append(parts.get(i));
		}
		return sb.toString();
	}

	private static boolean interesting(Class<?> c) {
		String n = c.getName();
		return n.startsWith("net.minecraft") || n.startsWith("com.mojang") || n.startsWith("com.renderingportal") || n.startsWith("net.fabricmc")
				|| n.startsWith("it.unimi") || n.startsWith("org.joml") || n.startsWith("com.google.common");
	}

	private static void collect(Object o, List<Object[]> out, java.util.Set<Class<?>> staticsDone) {
		Class<?> cls = o.getClass();
		if (o instanceof Class || o instanceof ClassLoader || o instanceof Thread || o instanceof java.lang.ref.Reference || o instanceof Module) {
			if (o instanceof java.lang.ref.WeakReference) {
				return;
			}
			return;
		}
		if (cls.isArray()) {
			if (!cls.getComponentType().isPrimitive()) {
				int n = Array.getLength(o);
				for (int i = 0; i < n && i < 100000; i++) {
					out.add(new Object[] {Array.get(o, i), "[" + i + "]"});
				}
			}
			return;
		}
		if (o instanceof Map<?, ?> m) {
			try {
				for (Map.Entry<?, ?> e : new ArrayList<>(m.entrySet())) {
					out.add(new Object[] {e.getKey(), "map key"});
					out.add(new Object[] {e.getValue(), "map value of " + e.getKey()});
				}
			} catch (RuntimeException ignored) {
			}
			if (!interesting(cls)) {
				return;
			}
		} else if (o instanceof Collection<?> c) {
			try {
				int i = 0;
				for (Object e : new ArrayList<>(c)) {
					out.add(new Object[] {e, "element " + (i++)});
				}
			} catch (RuntimeException ignored) {
			}
			if (!interesting(cls)) {
				return;
			}
		} else if (o instanceof Optional<?> opt) {
			opt.ifPresent(v -> out.add(new Object[] {v, "optional"}));
			return;
		} else if (o instanceof AtomicReference<?> ar) {
			out.add(new Object[] {ar.get(), "atomic"});
			return;
		}
		if (!interesting(cls)) {
			return;
		}
		for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
			if (!interesting(c)) {
				break;
			}
			boolean doStatics = staticsDone.add(c);
			for (Field f : c.getDeclaredFields()) {
				if (f.getType().isPrimitive()) {
					continue;
				}
				boolean isStatic = Modifier.isStatic(f.getModifiers());
				if (isStatic && !doStatics) {
					continue;
				}
				try {
					f.setAccessible(true);
					Object v = f.get(isStatic ? null : o);
					if (v != null) {
						out.add(new Object[] {v, (isStatic ? "static " : "") + c.getSimpleName() + "." + f.getName()});
					}
				} catch (Throwable ignored) {
				}
			}
		}
	}
}
