/**
 * The part of the administration service that does not depend on a forge: the failure it answers
 * with, the repository address, deploy keys read page by page and compared by key material, and a
 * repository made once. Each forge adapter supplies the calls and the mapping of its client's
 * failures.
 */
@NullMarked
package org.fuin.porelo.build.http.admin;

import org.jspecify.annotations.NullMarked;
