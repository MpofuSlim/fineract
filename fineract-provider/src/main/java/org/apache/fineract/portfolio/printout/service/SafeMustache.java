/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.portfolio.printout.service;

import com.github.mustachejava.DefaultMustacheFactory;
import com.github.mustachejava.Mustache;
import com.github.mustachejava.MustacheResolver;
import com.github.mustachejava.reflect.ReflectionObjectHandler;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Mustache for layouts the bank writes. A layout is trusted to be HTML, not to reach anything else: it can include no
 * other file ({{> name}} finds nothing, so the layout is refused), and a name resolves only to a key of the data given,
 * never to a method or field of an object. {{name}} is HTML-escaped; {{{name}}} is not, so layouts should keep to the
 * double braces.
 */
public final class SafeMustache {

    private static final MustacheResolver NO_FILES = name -> null;

    private SafeMustache() {}

    /** Compiles a layout; throws a MustacheException naming the problem when it is not valid. */
    public static Mustache compile(final String body, final String name) {
        final DefaultMustacheFactory factory = new DefaultMustacheFactory(NO_FILES);
        factory.setObjectHandler(new KeysOnly());
        return factory.compile(new StringReader(body), name);
    }

    public static String render(final String body, final String name, final Map<String, Object> data) {
        final StringWriter out = new StringWriter();
        compile(body, name).execute(out, data);
        return out.toString();
    }

    /** Looks names up in maps only. */
    static final class KeysOnly extends ReflectionObjectHandler {

        @Override
        protected void checkMethod(final Method member) throws NoSuchMethodException {
            throw new NoSuchMethodException(member.getName());
        }

        @Override
        protected void checkField(final Field member) throws NoSuchFieldException {
            throw new NoSuchFieldException(member.getName());
        }
    }
}
